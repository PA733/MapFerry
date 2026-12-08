#!/usr/bin/env python3
"""Verify the standard search transport's handle, callback and owning request in Maps DEX."""
import argparse
import json
from pathlib import Path
import sys
import zipfile

if __package__:
    from .dex import apk_paths
    from .locate import descriptor as type_descriptor, identify
    from .relations import Index, MissingEvidence, captures, descriptor, insns, overwrites, refs, sig, unique
    from .request_destination import request_destination
    from .request_listener import request_listener
else:
    from dex import apk_paths
    from locate import descriptor as type_descriptor, identify
    from relations import Index, MissingEvidence, captures, descriptor, insns, overwrites, refs, sig, unique
    from request_destination import request_destination
    from request_listener import request_listener


def publication(body, factory, active, start):
    """Only accept a factory result stored and then launched through the very same field."""
    idx = unique((i for i, row in enumerate(body) if row[3] == factory), "standard factory call")
    tail = body[idx + 1:]
    if len(tail) < 4:
        raise MissingEvidence("truncated handle publication")
    result, write, read = tail[:3]
    if (result[1] != 0x0c or write[1] != 0x5b or read[1] != 0x54
            or write[3] != active or read[3] != active
            or write[4][0] != result[4][0] or write[4][1] != read[4][1]):
        raise MissingEvidence("factory result does not reach the current handle")
    rest = tail[3:]
    receiver = read[4][0]
    # The release build inserts Object.getClass() as a null check.
    if rest[0][3] == ("Ljava/lang/Object;", "getClass", (), "Ljava/lang/Class;") and rest[0][4] == (receiver,):
        rest = rest[1:]
    if not rest or rest[0][1] not in (0x72, 0x78) or rest[0][3] != start or rest[0][4] != (receiver,):
        raise MissingEvidence("current handle does not launch immediately")
    return idx, write[0], rest[0][0]


def callback_forwarder(method, owner_field, complete):
    body = list(insns(method))
    registers, incoming, _ = method.code_units()
    this = registers - incoming
    if len(body) != 3 or incoming != 4:
        return False
    read, call, end = body
    return (read[1] == 0x54 and read[3] == owner_field and read[4][1] == this
            and read[4][0] not in (this + 1, this + 2, this + 3)
            and call[1] in (0x6e, 0x74) and call[3] == complete
            and call[4] == (read[4][0], this + 1, this + 2, this + 3) and end[1] == 0x0e)


def argument_word(params, wanted):
    position = unique((i for i, ty in enumerate(params) if ty == wanted), "callback parameter")
    return 1 + sum(2 if ty in ("D", "J") else 1 for ty in params[:position])


def final_instance_field(f):
    return f.access & 0x10 and not f.access & 0x08


def producer(body, before, register, moves=(7, 8, 9)):
    """Follow moves back to the producer within this straight-line stretch."""
    for i in range(before - 1, -1, -1):
        row = body[i]
        op = row[1]
        if 0x28 <= op <= 0x2c or 0x32 <= op <= 0x3d or 0x0e <= op <= 0x11 or op == 0x27:
            break
        if overwrites(row, register):
            if op in moves:
                register = row[4][1]
            else:
                return row, register
    return None, register


def supplied_parameter(method, body, before, register, word, moves=(7, 8, 9)):
    row, source = producer(body, before, register, moves)
    registers, incoming, _ = method.code_units()
    return (row is None and source == registers - incoming + word
            and not any(overwrites(r, source) for r in body[:before]))


def callback_argument_path(ix, body, site, factory, manager_field, handle_field):
    callback = manager_field[2]
    word = argument_word(factory[2], callback)
    load, _ = producer(body, site, body[site][4][word])
    if load is None or load[1] != 0x54 or load[3] != manager_field or load[4][1] != body[site + 2][4][1]:
        raise MissingEvidence("standard factory did not receive the current manager callback")
    make = ix.methods[factory]
    factory_body = list(insns(make))
    i = unique((i for i, row in enumerate(factory_body) if row[2] == "call"
                and row[3][:2] == (handle_field[0], "<init>")), "handle construction")
    ctor_ref = factory_body[i][3]
    ctor_word = argument_word(ctor_ref[2], callback)
    if not supplied_parameter(make, factory_body, i, factory_body[i][4][ctor_word], word):
        raise MissingEvidence("factory did not forward its own callback parameter")
    ctor = ix.methods[ctor_ref]
    stores = list(insns(ctor))
    j = unique((j for j, row in enumerate(stores) if row[1] == 0x5b and row[3] == handle_field),
               "handle callback store")
    if not supplied_parameter(ctor, stores, j, stores[j][4][0], ctor_word):
        raise MissingEvidence("handle did not store the supplied callback")
    return ctor


def mode_edges(method, mode):
    """Resolve if mode != 2, if mode == 3, and if !policy() on the same receiver."""
    body = list(insns(method))
    registers, incoming, units = method.code_units()
    this = registers - incoming
    by_pc = {row[0]: i for i, row in enumerate(body)}

    def target(branch):
        pc = branch[0]
        delta = units[pc + 1]
        return by_pc.get(pc + (delta if delta < 0x8000 else delta - 0x10000), -1)

    def comparison(const, branch, op, literal):
        pair = units[branch[0]] >> 8
        return (const[1:4] == (0x12, "const", literal) and branch[1] == op
                and const[4][0] != mode_reg and {pair & 15, pair >> 4} == {const[4][0], mode_reg})

    read = unique((i for i, row in enumerate(body) if row[1] == 0x52 and row[3] == mode
                   and row[4][1] == this), "search mode read")
    mode_reg = body[read][4][0]
    if read + 2 >= len(body) or not comparison(body[read + 1], body[read + 2], 0x33, 2):
        raise MissingEvidence("missing mode-2 split")
    second = target(body[read + 2])
    if second <= read + 2 or second + 5 >= len(body) or not comparison(body[second], body[second + 1], 0x32, 3):
        raise MissingEvidence("missing mode-3 split")
    gate, call, outcome, branch = body[second + 2:second + 6]
    local = target(body[second + 1])
    if (gate[1] != 0x54 or gate[3][0] != mode[0] or gate[4][1] != this
            or call[1] not in (0x72, 0x78) or call[3][0] != gate[3][2] or call[3][2:] != ((), "Z")
            or call[4] != (gate[4][0],) or outcome[1] != 0x0a or branch[1] != 0x38
            or branch[4] != outcome[4] or local <= second + 5 or target(branch) != local):
        raise MissingEvidence("mode 3 and the host online veto do not reach the same block")
    return gate[3], call[3], body[read + 3:second], body[second + 6:local], body[local:]


def online_policy(ix, handle, proto, start, ctor):
    mode = unique(((f.owner, f.name, f.type) for f in ix.classes[handle].fields
                   if final_instance_field(f) and f.type == "I"), "final transport mode")
    gate, policy, online, mixed, local = mode_edges(start, mode)
    fields = ix.classes[handle].fields
    if not any((f.owner, f.name, f.type) == gate and final_instance_field(f) for f in fields):
        raise MissingEvidence("online policy holder is not a final handle field")
    if policy not in ix.methods:
        raise MissingEvidence("missing online policy method")
    ctor_body = list(insns(ctor))
    this = ctor.code_units()[0] - ctor.code_units()[1]
    for field, store_op, moves in ((mode, 0x59, (1, 2, 3)), (gate, 0x5b, (7, 8, 9))):
        store = unique((i for i, r in enumerate(ctor_body) if r[1] == store_op and r[3] == field
                        and r[4][1] == this), "constructor policy field store")
        if not supplied_parameter(ctor, ctor_body, store, ctor_body[store][4][0],
                                  argument_word(ctor.params, field[2]), moves):
            raise MissingEvidence("transport policy field not supplied by constructor")
    network = unique((ref for _, _, kind, ref, _ in online if kind == "call" and ref[2] == (proto,)
                      and ref[3] == "Lcom/google/common/util/concurrent/ListenableFuture;"), "online request call")
    local_call = unique((ref for _, _, kind, ref, _ in local if kind == "call" and ref[2][:1] == (proto,)
                         and ref[2][-1] == "Ljava/util/concurrent/Executor;"), "local request call")
    online_calls = {r[3] for r in online if r[2] == "call"}
    mixed_calls = {r[3] for r in mixed if r[2] == "call"}
    local_calls = {r[3] for r in local if r[2] == "call"}
    # The local arm returns without jumping back into either network path.
    ret = unique((i for i, r in enumerate(local) if r[1] == 0x0e), "local transport return")
    if (network in local_calls or local_call in online_calls or not {local_call, network} <= mixed_calls
            or any(0x28 <= r[1] <= 0x2c or 0x32 <= r[1] <= 0x3d for r in local[:ret])):
        raise MissingEvidence("unrecognized local/network backend split")
    return mode, gate, policy


def ends_before_callback(method, field, handle_cb, callback):
    """A successful response skips the callback when stopped, otherwise sets the same bit first."""
    body = list(insns(method))
    registers, incoming, units = method.code_units()
    this = registers - incoming
    if incoming != 2:
        return False
    returns = {pc for pc, op, _, _, _ in body if op == 0x0e}
    for i in range(len(body) - 8):
        read, test, unlock, skip, store, delegate, status, flag, call = body[i:i + 9]
        if not (read[1] == 0x55 and read[3] == field and read[4][1] == this
                and test[1] == 0x38 and test[4] == (read[4][0],)
                and test[0] + units[test[0] + 1] == store[0]
                and unlock[1] == 0x1e and unlock[4] == (this,)
                and skip[1] == 0x28 and skip[0] + skip[4][0] in returns
                and store[1] == 0x5c and store[3] == field and store[4][1] == this
                and delegate[1] == 0x54 and delegate[3] == handle_cb and delegate[4][1] == this
                and status[1:4] == flag[1:4] == (0x12, "const", 0)
                and call[1] in (0x72, 0x78) and call[3] == callback
                and call[4] == (delegate[4][0], this + 1, status[4][0], flag[4][0])):
            continue
        writes = [row for row in body[:i + 4] if overwrites(row, store[4][0])]
        if (writes and writes[-1][1:4] == (0x12, "const", 1)
                and not any(overwrites(row, this + 1) for row in body[:i + 8])):
            return True
    return False


def terminal_field(ix, handle, manager, active, start, handle_cb, callback, execute, store_index):
    # Manager releases its prior handle through the transport's cancellation method during replacement.
    before_store = {r[3] for r in execute[:store_index] if r[2] == "call" and r[3][0] == manager}
    candidates = set()
    for ref in before_store:
        m = ix.methods[ref]
        body = list(insns(m))
        if m.params or m.returns != "V" or not any(r[1] == 0x5b and r[3] == active for r in body):
            continue
        for read, test, call in zip(body, body[1:], body[2:]):
            if (read[1] == 0x54 and read[3] == active and test[1] == 0x38 and test[4] == (read[4][0],)
                    and call[1] in (0x72, 0x78) and call[4] == test[4] and call[3] != start
                    and (call[3][0], call[3][2:]) == (active[2], ((), "V"))):
                candidates.add((handle, *call[3][1:]))
    cancel = ix.methods[unique(candidates, "prior handle cancellation call")]
    rows = list(insns(cancel))
    this = cancel.code_units()[0] - 1
    if len(rows) < 3:
        raise MissingEvidence("missing handle cancellation")
    lock, one, write = rows[:3]
    if (lock[1] != 0x1d or lock[4] != (this,) or one[1:4] != (0x12, "const", 1)
            or write[1] != 0x5c or (write[3][0], write[3][2]) != (handle, "Z")
            or write[4] != (one[4][0], this)):
        raise MissingEvidence("cancellation did not set a handle terminal bit")
    field = write[3]
    success = unique((sig(m) for m in ix.classes[handle].methods if m.params == (callback[2][0],)
                      and m.returns == "V" and ends_before_callback(m, field, handle_cb, callback)),
                     "terminal-bit-guarded native response delivery")
    return field, sig(cancel), success


def verify(paths, profile=None):
    hashes = sorted(a["sha256"] for a in identify(paths)["apks"])
    if profile is None:
        # The baseline code APK is recorded by the published locator evidence.
        source = Path(__file__).resolve().parents[2] / "docs/verification/1068905304/static.json"
        expected = [v["sha256"] for v in json.loads(source.read_text())["baseline"]["apks"]]
    elif "apkSha256" in profile:
        expected = profile["apkSha256"]
    else:
        expected = [v["sha256"] for v in profile["target"]["apks"]]
    if hashes != sorted(expected):
        raise MissingEvidence("APK set differs from the selected profile")

    def cls(key):
        return type_descriptor(profile["classes"][key] if profile else key)

    def member(group, key):
        return profile[group][key] if profile else key.split("#")[1].split("(")[0]

    ix = Index(paths)
    manager, handle, request = map(cls, ("awnr", "awnt", "awmp"))
    result_args = (cls("crbs"), cls("io.grpc.Status$Code"), "Z")
    execute = (manager, member("methods", "awnr#e(awmp)"), (request,), "V")
    complete = (manager, member("methods", "awnr#c(crbs,io.grpc.Status$Code,boolean)"), result_args, "V")
    start_name = member("methods", "awnt#c()")
    concrete_start = (handle, start_name, (), "V")
    active = (manager, member("fields", "awnr#j"), cls("axma"))
    active_request = (manager, member("fields", "awnr#k"), request)
    start = (active[2], start_name, (), "V")
    if complete not in ix.methods or start not in ix.methods or concrete_start not in ix.methods:
        raise MissingEvidence("missing native start or completion declaration")

    body = list(insns(ix.methods[execute]))
    factory = unique((r[3] for r in body if r[2] == "call" and r[3][3] == handle), "standard handle factory")
    site, store_pc, start_pc = publication(body, factory, active, start)
    req_index = unique((i for i, r in enumerate(body[:site]) if r[1] == 0x5b and r[3] == active_request),
                       "current request store")
    req_write = body[req_index]
    if (not supplied_parameter(ix.methods[execute], body, req_index, req_write[4][0], 1)
            or not supplied_parameter(ix.methods[execute], body, req_index, req_write[4][1], 0)):
        raise MissingEvidence("manager did not publish the incoming request")

    def shared_callback(field):
        iface = ix.classes.get(field.type)
        if not final_instance_field(field) or not iface or not iface.access & 0x200:
            return False
        methods = [m for m in iface.methods if not m.name.startswith("<")]
        return (len(methods) == 1 and methods[0].params == result_args and methods[0].returns == "V"
                and methods[0].access & 0x400)

    manager_cb = unique((f for f in ix.classes[manager].fields if shared_callback(f)), "manager callback field")
    handle_cb = unique((f for f in ix.classes[handle].fields if f.type == manager_cb.type and final_instance_field(f)),
                       "handle callback field")
    callback = unique((m for m in ix.classes[manager_cb.type].methods if m.params == result_args
                       and not m.access & 8), "transport callback")
    def field_ref(f):
        return (f.owner, f.name, f.type)

    ctor = callback_argument_path(ix, body, site, factory, field_ref(manager_cb), field_ref(handle_cb))
    mode, policy_holder, policy_method = online_policy(ix, handle, cls("crbo"), ix.methods[concrete_start], ctor)
    wrappers = set()
    for m in ix.classes[manager].methods:
        if m.name != "<init>":
            continue
        ctor = list(insns(m))
        registers, incoming, _ = m.code_units()
        this = registers - incoming
        for alloc, init, store in zip(ctor, ctor[1:], ctor[2:]):
            if (alloc[1] == 0x22 and init[1] in (0x70, 0x76) and init[3] == (alloc[3], "<init>", (manager,), "V")
                    and store[1] == 0x5b and store[3] == field_ref(manager_cb)
                    and init[4] == store[4] == (alloc[4][0], this)
                    and manager_cb.type in ix.classes[alloc[3]].interfaces):
                wrappers.add(alloc[3])
    wrapper = unique(wrappers, "manager-allocated callback implementation")
    owner = unique((f for f in ix.classes[wrapper].fields if final_instance_field(f) and f.type == manager),
                   "callback's owning manager")
    if captures(ix.methods[(wrapper, "<init>", (manager,), "V")]).get(1) != field_ref(owner):
        raise MissingEvidence("callback did not capture the constructing manager")
    impl = ix.methods[(wrapper, callback.name, *sig(callback)[2:])]
    if not callback_forwarder(impl, field_ref(owner), complete):
        raise MissingEvidence("callback does not forward the response, status and flag to its captured manager")
    if not any(sig(callback) in refs(m, "call") and field_ref(handle_cb) in refs(m, "field")
               for m in ix.classes[handle].methods):
        raise MissingEvidence("standard handle has no consumer for this completion interface")

    stopped, handle_cancel, handle_deliver = terminal_field(
        ix, handle, manager, active, start, field_ref(handle_cb), sig(callback), body, req_index)
    return {"schema": 1, "apkSha256": hashes, **request_listener(ix, request), **request_destination(ix, execute),
            "execute": descriptor(execute), "factory": descriptor(factory),
            "activeRequest": descriptor(active_request), "activeHandle": descriptor(active),
            "standardStart": descriptor(concrete_start), "managerCallback": descriptor(field_ref(manager_cb)),
            "handleCallback": descriptor(field_ref(handle_cb)), "callbackOwner": descriptor(field_ref(owner)),
            "callbackForwarder": descriptor(sig(impl)), "completion": descriptor(complete),
            "modeField": descriptor(mode), "onlineGateField": descriptor(policy_holder),
            "onlineGateMethod": descriptor(policy_method),
            "stoppedField": descriptor(stopped), "nativeHandleCancel": descriptor(handle_cancel),
            "nativeHandleSuccess": descriptor(handle_deliver),
            "codeUnitOffsets": {"activeRequestStore": req_write[0], "factory": body[site][0],
                                "standardHandleStore": store_pc, "start": start_pc}}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    choice = parser.add_mutually_exclusive_group(required=True)
    choice.add_argument("--reference", action="store_true", help="use the recorded 26.49 baseline code APK")
    choice.add_argument("--profile", type=Path, help="verified module profile or locator static.json")
    parser.add_argument("apks", nargs="+", type=Path)
    args = parser.parse_args()
    profile = json.loads(args.profile.read_text()) if args.profile else None
    print(json.dumps(verify(apk_paths(args.apks), profile), indent=2))


if __name__ == "__main__":
    try:
        main()
    except (KeyError, ValueError, OSError, zipfile.BadZipFile) as error:
        sys.exit(f"Cannot prove the standard Maps transport: {error}")
