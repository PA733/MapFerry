#!/usr/bin/env python3
"""Locate candidate typed online directions RPC bindings in a Maps code APK.

The output is for reviewing an update. It does not enable a runtime profile.
"""
import argparse
import json
from pathlib import Path

from relations import Index, descriptor, insns, overwrites, refs, sig, unique
from resources import resource_names

MESSAGE = "Lcom/google/protobuf/MessageLite;"
FUTURE = "Lcom/google/common/util/concurrent/ListenableFuture;"
OBJECT = "Ljava/lang/Object;"
VIEW = "Landroid/view/View;"


def literal_calls(method, target):
    """Only direct constant arguments count as evidence for the selected action."""
    rows = list(insns(method))
    for i, row in enumerate(rows):
        if row[2] == "call" and row[3] == target:
            prev = rows[i - 1] if i else None
            if not prev or prev[2] != "const" or prev[4][0] != row[4][-1]:
                raise ValueError("unverified caller of " + descriptor(target))
            yield prev[3]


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
    valid = unique(candidates, "place prefetch check")
    calls = [(method, value) for method in index.anchor("call", valid) for value in literal_calls(method, valid)]
    if [m for m, v in calls if v != 0] != [click]:
        raise ValueError("place prefetch predicate no longer distinguishes the explicit click")
    return {"click": descriptor(sig(click)), "prefetchUsable": descriptor(valid),
            "nonClickChecks": sum(v == 0 for _, v in calls)}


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
    shared = refs(index.methods[handler], "call") & refs(index.methods[dispatch], "call")
    gate = unique((ref for ref in shared if ref[2:] == ((action[2][1], "I"), "Z")),
                  "step preview upgrade predicate")
    for path in (handler, dispatch):
        if list(literal_calls(index.methods[path], gate)) != [2]:
            raise ValueError("step preview no longer uses the same upgrade action")
    return {"previewClick": descriptor(action), "selectedTripPreview": descriptor(handler),
            "upgradePredicate": descriptor(gate), "previewAction": 2,
            "mapDispatch": descriptor(dispatch), "openStepMap": descriptor(sig(opener)), "stepMapScreen": screen}


def online_dispatch(index, request, callback):
    """Get the common RPC wrapper directly from the preview, independent of the continuation."""
    fetch = unique(index.anchor("string", "DirectionsFetcherImpl.fetchDirections - sendOnline"),
                   "online directions preview")
    packet = unique((call[3] for call in refs(fetch, "call")
                     if call[2][:4] == (request, "Z", "Z", "J") and call[3] in index.classes),
                    "typed online request envelope")
    send = unique((call for call in refs(fetch, "call")
                   if call[2] == (packet,) and call[3] in index.classes and call in index.methods),
                  "typed directions dispatch")
    fields = [f for f in index.classes[packet].fields if f.access & 0x18 == 0x10]
    body = unique(((packet, f.name, f.type) for f in fields if f.type == request), "directions packet body")
    interfaces = index.classes[callback.owner].interfaces
    sink = unique(((packet, f.name, f.type) for f in fields if f.type in interfaces), "directions packet callback")
    for member in (body, sink):
        if member not in refs(index.methods[send], "field"):
            raise ValueError("online dispatch does not read " + descriptor(member))
    return send, body, sink


def summary_cache(index, preview):
    """Locate the exact cached detail level consulted by the native Directions action."""
    state, edge = preview["currentSelection"].split("->")
    selection = edge.split(":")[1]
    click = unique(index.anchor("string", "PlacesheetDirectionsButtonClicked"), "place directions button")
    readers = {}
    for candidate in refs(click, "call"):
        if candidate[0] != state or candidate[2] or candidate not in index.methods:
            continue
        level = candidate[3]
        if level not in index.classes or not any("SUMMARY" in refs(m, "string") and "MIXED" in refs(m, "string")
                                                for m in index.classes[level].methods if m.name == "<clinit>"):
            continue
        reads = refs(index.methods[candidate], "field")
        if not any(descriptor(f) == preview["currentSelection"] for f in reads):
            continue
        detail = unique((f for f in reads if f[0] == selection and f[2] == level), "cached detail level")
        fields = [f.name for f in index.classes[selection].fields if f.access & 0x18 == 0x10 and f.type == level]
        if fields != [detail[1]]:
            raise ValueError("ambiguous cached detail field")
        readers[candidate] = detail
    reader = unique(readers, "summary selection reader")
    rows = list(insns(click))
    pc = unique((i for i, r in enumerate(rows) if r[2:4] == ("call", reader)), "summary read site")
    if pc + 3 >= len(rows):
        raise ValueError("truncated cache decision")
    result, enum, branch = rows[pc+1:pc+4]
    if (result[1] != 0x0c or enum[1] != 0x62 or enum[3][0] != reader[3] or branch[1] not in (0x32, 0x33)
            or set(branch[4]) != {result[4][0], enum[4][0]}):
        raise ValueError("unrecognized native cache decision")
    initializer, = (m for m in index.classes[reader[3]].methods if m.name == "<clinit>")
    name = None
    for _, opcode, kind, value, _ in insns(initializer):
        if kind == "string":
            name = value
        if opcode == 0x69 and value == enum[3]:
            if name != "SUMMARY":
                raise ValueError("cache no longer compares against SUMMARY")
            break
    else:
        raise ValueError("no SUMMARY enum assignment")
    return {"reader": descriptor(reader), "requestDetail": descriptor(readers[reader]),
            "comparedLevel": descriptor(enum[3])}


def preview_envelope(index, request, dispatch):
    """Link the preview and reroute paths before they hand off to the same RPC."""
    fetch = unique(index.anchor("string", "DirectionsFetcherImpl.fetchDirections - sendOnline"),
                   "online directions preview")
    rows = list(insns(fetch))
    send = unique((i for i, row in enumerate(rows) if row[2] == "call" and descriptor(row[3]) == dispatch),
                  "shared online directions dispatch")
    packet = rows[send][3][2][0]
    create = unique((i for i, r in enumerate(rows[:send]) if r[2] == "call"
                     and r[3][2][:4] == (request, "Z", "Z", "J") and r[3][3] == packet),
                    "online directions packet")
    if (rows[create + 1][1] != 0x0c or rows[create + 1][4][0] != rows[send][4][-1]
            or any(overwrites(r, rows[send][4][-1]) for r in rows[create + 2:send])):
        raise ValueError("online directions packet was replaced")
    subscriber = rows[create][4][-2]
    capture = next((r for r in reversed(rows[:create]) if overwrites(r, subscriber)), None)
    if not capture or capture[1] != 0x54 or capture[3][0] != fetch.owner or capture[3][2] != rows[create][3][2][-2]:
        raise ValueError("online preview subscriber is not a fetcher field")

    # Fetcher state retains both the exact outgoing message and the selection
    # that was used to encode it. A second such slot makes this check fail.
    selection = fetch.params[0]
    snapshots = set()
    for method in index.classes[fetch.owner].methods:
        if method.params or method.returns not in index.classes:
            continue
        fields = [f for f in index.classes[method.returns].fields if f.access & 0x18 == 0x10]
        if any(f.type == request for f in fields) and any(f.type == selection for f in fields):
            snapshots.add(method.returns)
    snapshot = unique(snapshots, "directions preview state")
    def member(ty):
        return descriptor(unique(((snapshot, f.name, ty) for f in index.classes[snapshot].fields
                                  if f.type == ty and f.access & 0x18 == 0x10), "preview state " + ty))
    return {"fetch": descriptor(sig(fetch)), "dispatch": dispatch, "onlineSubscriber": descriptor(capture[3]),
            "currentRequest": member(request), "currentSelection": member(selection)}


def reroute_bindings(index, request, response, network, send):
    check = unique(index.anchor("string", "expected to have a location and route for reroute requests."),
                   "navigation reroute validation")
    # Both branches own the same request and prepare the same envelope. One calls
    # the offline API directly; the other unwraps the envelope for GmmNetwork.
    controller = index.classes[check.owner]
    offline = unique((m for m in index.anchor("string", "getDirections")
                      if m.params[:1] == (request,) and len(m.params) == 4 and response in refs(m, "type")),
                     "local directions service")
    offline_apis = index.classes[offline.owner].interfaces
    local_dispatch = unique((m for m in controller.methods for call in refs(m, "call")
                             if call[0] in offline_apis and call[1:] == sig(offline)[1:]), "local reroute branch")
    envelope_factory = unique((call for call in refs(local_dispatch, "call")
                               if request in call[2] and call[3] != offline.returns), "directions envelope builder")
    online = unique((m for m in controller.methods
                     if m != local_dispatch and envelope_factory in refs(m, "call")), "online reroute branch")
    dispatch = unique((call for call in refs(online, "call")
                       if call[2:] == ((envelope_factory[3],), offline.returns)), "online directions dispatch")
    network_apis = index.classes[network].interfaces
    bridge = unique((call for call in refs(index.methods[dispatch], "call")
                     if call in index.methods and call[0] in index.classes
                     and request in refs(index.methods[call], "type") and
                     any(target[0] in network_apis and target[2][:1] == (MESSAGE,)
                         for target in refs(index.methods[call], "call"))), "typed online directions bridge")
    network_api = unique((target for target in refs(index.methods[bridge], "call")
                          if target[0] in network_apis and target[2][:1] == (MESSAGE,)), "online network interface")
    network_method = index.methods[(network, *network_api[1:])]
    # GmmNetwork constructs a continuation via a supplier. Check that this
    # path actually constructs the same continuation as other online RPCs.
    reachable = {sig(network_method)}
    pending = list(reachable)
    while pending:
        for call in refs(index.methods[pending.pop()], "call"):
            if call[0] == network and call in index.methods and call not in reachable:
                reachable.add(call)
                pending.append(call)
    prepare = unique((m for m in index.anchor("string", "GmmNetwork.prepareRpc")
                      if sig(m) in reachable), "network prepare")
    unique((owner for owner in refs(prepare, "type") if owner in index.classes and
            any(send[0] in refs(m, "type") for m in index.classes[owner].methods)), "online send supplier")
    request_field = unique((f for f in refs(online, "field") if f[0] == check.owner and f[2] == request
                            and f in refs(local_dispatch, "field")), "reroute request field")
    callbacks = {}
    for label, branch in (("online", online), ("offline", local_dispatch)):
        rejected = index.anchor("string", f"Rejecting non-navigable {label} directions response for requestType=%s.")
        callback = unique((m for m in rejected if m.owner in refs(branch, "type")),
                          f"{label} navigation candidate callback")
        rows = list(insns(branch))
        ctor = unique((i for i, row in enumerate(rows) if row[2] == "call"
                       and row[3][:2] == (callback.owner, "<init>") and row[3][2][-1:] == ("I",)),
                      f"{label} candidate callback constructor")
        register = rows[ctor][4][-1]
        writer = next((row for row in reversed(rows[:ctor]) if overwrites(row, register)), None)
        if not writer or writer[2] != "const":
            raise ValueError(f"unrecognized {label} callback discriminator")
        callbacks[label] = {"method": descriptor(sig(callback)), "constructorArm": writer[3]}
    return {"validation": descriptor(sig(check)), "requestField": descriptor(request_field),
            "onlineBranch": descriptor(sig(online)), "onlineDispatch": descriptor(dispatch),
            "onlineBridge": descriptor(bridge), "network": descriptor(sig(network_method)),
            "continuation": descriptor(send), "localBranch": descriptor(sig(local_dispatch)),
            "localService": descriptor(sig(offline)), "candidateCallbacks": callbacks}


def locate(apk, include_place_card=False, include_drive_preview=False, include_reroute=False):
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

    dispatch, body, sink = online_dispatch(index, request, callback)
    report = {"request": request, "response": response, "callback": descriptor(sig(callback)),
              "send": descriptor(dispatch), "requestField": descriptor(body), "callbackField": descriptor(sink),
              "previewEnvelope": preview_envelope(index, request, descriptor(dispatch))}
    if include_place_card:
        report["placeCard"] = place_card_bindings(index)
        report["placeCard"]["cache"] = summary_cache(index, report["previewEnvelope"])
    if include_drive_preview:
        report["drivePreview"] = drive_preview_bindings(index, apk)
    if include_reroute:
        # This deeper continuation is evidence of the online branch only.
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
        report["reroute"] = reroute_bindings(index, request, response, network, method)
        if report["reroute"]["onlineDispatch"] != report["send"]:
            raise ValueError("reroute and preview no longer share the same dispatch")
    return report


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("--place-card", action="store_true", help="also locate the explicit click and prefetch check")
    parser.add_argument("--drive-preview", action="store_true", help="also locate the Preview button and native step map")
    parser.add_argument("--reroute", action="store_true", help="also trace online and local navigation rerouting")
    args = parser.parse_args()
    print(json.dumps(locate(args.apk, args.place_card, args.drive_preview, args.reroute), indent=2))
