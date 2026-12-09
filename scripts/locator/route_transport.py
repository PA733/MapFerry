#!/usr/bin/env python3
"""Locate candidate typed online directions RPC bindings in a Maps code APK.

The output is for reviewing an update. It does not enable a runtime profile.
"""
import argparse
import json
from pathlib import Path

from relations import Index, descriptor, insns, refs, sig, unique
from resources import resource_names

MESSAGE = "Lcom/google/protobuf/MessageLite;"
FUTURE = "Lcom/google/common/util/concurrent/ListenableFuture;"
OBJECT = "Ljava/lang/Object;"
VIEW = "Landroid/view/View;"


def place_card_bindings(index):
    click = unique(index.anchor("string", "PlacesheetDirectionsButtonClicked"), "place directions button")
    rows = list(insns(click))
    # The click asks the controller whether the prefetch is usable (argument true).
    # That method reads the clock and compares the two location samples.
    candidates = []
    for previous, row in zip(rows, rows[1:]):
        _, opcode, kind, target, registers = row
        if (opcode not in (0x6e, 0x74) or kind != "call" or target[2:] != (("Z",), "Z")
                or previous[2:4] != ("const", 1) or previous[4][0] != registers[-1]):
            continue
        predicate = index.methods.get(target)
        if predicate is None:
            continue
        signatures = [ref for _, k, ref in predicate.instructions() if k == "call"]
        if (any(ref[2:] == ((), "J") for ref in signatures)
                and any(ref[2:] == ((ref[0],), "F") for ref in signatures)):
            candidates.append(target)
    return {"click": descriptor(sig(click)), "prefetchUsable": descriptor(unique(candidates, "place prefetch check"))}


def controller_calls(listener, button):
    rows = list(insns(listener))
    for i, (_, opcode, kind, target, regs) in enumerate(rows):
        if opcode not in (0x72, 0x78) or kind != "call" or len(target[2]) != 3 or target[3] != "V":
            continue
        # Match the interface receiver to a field on this button's click-listener arm.
        j = i - 1
        if j >= 0 and rows[j][1] == 0x1f and rows[j][4][0] == regs[-1]:
            j -= 1
        if (j >= 0 and rows[j][1] == 0x54 and rows[j][3][0] == button
                and rows[j][3][2] == target[0] and rows[j][4][0] == regs[0]):
            yield target


def drive_preview_bindings(index, apk):
    # Identify the screen by its lifecycle event and the factory that packs the
    # route and two indexes into its arguments.
    screen = unique((m.owner for m in index.anchor("string", "RoutePreviewMapHelper.onCreate-ghostEntitiesLock")),
                    "step map screen")
    creators = index.anchor("string", "currentStepIndex") & index.anchor("string", "tripIndex")
    opener = unique((m for m in creators if m.params[-2:] == ("I", "I") and m.returns == "V"
                     and "storageItem" in refs(m, "string")
                     and (screen, "<init>", (), "V") in refs(m, "call")), "step map factory")

    # Preview and Start are adjacent buttons with the same callback signature.
    label = unique((rid for rid, name in resource_names([apk]).items()
                    if name == "string/NAVIGATION_FAB_LABEL_PREVIEW"), "Preview button label")
    actions = set()
    for ctor in index.anchor("const", label):
        if ctor.name != "<init>":
            continue
        factories = (m for m in index.classes[ctor.owner].methods
                     if m.returns == "Landroid/view/View$OnClickListener;")
        for factory in factories:
            listeners = (ref for op, kind, ref in factory.instructions() if op == 0x22 and kind == "type")
            for owner in listeners:
                listener = index.methods.get((owner, "onClick", (VIEW,), "V"))
                if listener is not None:
                    actions.update(controller_calls(listener, ctor.owner))
    action = unique(actions, "Preview click controller")
    # Both the compact overview and details fragment forward the selected trip
    # to the same handler. Fail if we cannot link it to the native step map.
    trip_error = "The provided Trip was not a member of the provided DirectionsGroup."
    candidates = {sig(m) for m in index.anchor("string", trip_error) if m.params[1:] == action[2]}
    handlers = set()
    for owner in index.classes:
        wrapper = index.methods.get((owner, *action[1:]))
        if wrapper:
            handlers.update(candidates & refs(wrapper, "call"))
    handler = unique(handlers, "selected trip Preview handler")
    dispatch = unique((ref for ref in refs(index.methods[handler], "call") if ref[2] == action[2][:2]
                       and ref[3] == "V" and ref in index.methods
                       and sig(opener) in refs(index.methods[ref], "call")), "step map dispatch")
    return {"previewClick": descriptor(action), "selectedTripPreview": descriptor(handler),
            "mapDispatch": descriptor(dispatch), "openStepMap": descriptor(sig(opener)), "stepMapScreen": screen}


def locate(apk, include_place_card=False, include_drive_preview=False):
    index = Index([apk])

    # The telemetry registry pairs each message class name with its RPC name.
    request_types = set()
    for method in index.anchor("string", "GetDirections"):
        rows = list(insns(method))
        for i, row in enumerate(rows[1:-1], 1):
            prev, after = rows[i - 1], rows[i + 1]
            if row[3] != "GetDirections" or prev[2] != "string" or after[2] != "call":
                continue
            candidate = "L" + prev[3].replace(".", "/") + ";"
            if candidate in index.classes and after[4][-2:] == (prev[4][0], row[4][0]):
                request_types.add(candidate)
    request = unique(request_types, "GetDirections request registration")

    invalid_response = "Invalid directions response. Either 'tactile_directions_response' or 'directions' isn't set."
    callback = unique(index.anchor("string", invalid_response), "directions success callback")
    registers, incoming, _ = callback.code_units()
    if callback.params[-1:] != (OBJECT,) or incoming != 3:
        raise ValueError("unrecognized directions callback")
    # The bridge casts its incoming payload before any register reuse.
    first = next(insns(callback))
    if first[1] != 0x1f or first[4][0] != registers - 1:
        raise ValueError("unknown response dispatch")
    response = first[3]

    # A transport continuation captures both the network and the outgoing message;
    # its returned future is already connected to Maps' original executor and callbacks.
    network_owners = {method.owner for method in index.anchor("string", "GmmNetwork.prepareRpc")
                      if MESSAGE in method.params}
    candidates = []
    for cls in index.classes.values():
        message_fields = [f for f in cls.fields if f.type == MESSAGE and not f.access & 8]
        owners = [f for f in cls.fields if f.type in network_owners and not f.access & 8]
        if len(message_fields) != 1 or len(owners) != 1:
            continue
        for method in cls.methods:
            if method.params == (OBJECT,) and method.returns == FUTURE:
                fields = {field.type for field in cls.fields}
                # The continuation sends via its captured transport interface and
                # returns a response future. A neighbouring permission continuation
                # has the same erased Java signature and captures the same message.
                if not any(op in (0x72, 0x78) and kind == "call" and ref[0] in fields
                           and ref[3] == FUTURE and len(ref[2]) == 2 and ref[2][1] in fields
                           for op, kind, ref in method.instructions()):
                    continue
                field = message_fields[0]
                candidates.append((sig(method), (cls.name, field.name, field.type), owners[0].type))
    method, field, network = unique(candidates, "online RPC continuation")
    report = {"request": request, "response": response, "callback": descriptor(sig(callback)),
            "send": descriptor(method), "requestField": descriptor(field), "network": network}
    if include_place_card:
        report["placeCard"] = place_card_bindings(index)
    if include_drive_preview:
        report["drivePreview"] = drive_preview_bindings(index, apk)
    return report


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("--place-card", action="store_true", help="also locate the explicit click and prefetch check")
    parser.add_argument("--drive-preview", action="store_true", help="also locate the Preview button and native step map")
    args = parser.parse_args()
    print(json.dumps(locate(args.apk, args.place_card, args.drive_preview), indent=2))
