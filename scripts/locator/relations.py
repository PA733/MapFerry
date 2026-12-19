"""Find Maps search and place-title paths from semantic anchors in the target APK."""
import argparse
from bisect import bisect_right
from collections import defaultdict, deque
import hashlib
import json
from pathlib import Path
import re
import struct
import sys
import zipfile

if __package__:
    from .dex import apk_paths, iter_classes
    from .resources import resource_names
    from .plain_request import request_predicate
    from .coordinate_identity import identity_context
    from .place_identity import place_identity
    from .selected_pin import selected_pin
else:
    from dex import apk_paths, iter_classes
    from resources import resource_names
    from plain_request import request_predicate
    from coordinate_identity import identity_context
    from place_identity import place_identity
    from selected_pin import selected_pin

STRING = "Ljava/lang/String;"
EXECUTE = ("Ljava/util/concurrent/Executor;", "execute", ("Ljava/lang/Runnable;",), "V")


def sig(method):
    return method.owner, method.name, method.params, method.returns


def descriptor(ref):
    if len(ref) == 3:
        owner, name, ty = ref
        return f"{owner}->{name}:{ty}"
    owner, name, params, ret = ref
    return f"{owner}->{name}({''.join(params)}){ret}"


class MissingEvidence(ValueError):
    pass


def unique(items, role):
    items = set(items)
    if len(items) != 1:
        raise MissingEvidence(f"{role}: {len(items)} candidates")
    return items.pop()


def refs(method, kind):
    return {value for _, k, value in method.instructions() if k == kind}


class Index:
    def __init__(self, paths):
        self.classes = {}
        self.methods = {}
        by_dex = defaultdict(list)
        for cls in iter_classes(paths):
            self.classes[cls.name] = cls
            for method in cls.methods:
                self.methods[sig(method)] = method
                if method.code_offset:
                    by_dex[method.dex].append((method.code_offset + 16, method))
        self.regions = {}
        for dex, regions in by_dex.items():
            regions.sort(key=lambda r: r[0])
            self.regions[dex] = ([p for p, _ in regions], [m for _, m in regions])

    def anchor(self, kind, value):
        # A byte match is just a fast index. Require an actual instruction at that PC.
        found = set()
        for dex, (starts, methods) in self.regions.items():
            if kind == "string":
                if value not in dex.strings:
                    continue
                idx = dex.strings.index(value)
                patterns = [(0x1b, struct.pack("<I", idx))]
                if idx <= 65535:
                    patterns.append((0x1a, struct.pack("<H", idx)))
            elif kind == "call":
                if value not in dex.methods:
                    continue
                target = struct.pack("<H", dex.methods.index(value))
                patterns = [(op, target) for op in (*range(0x6e, 0x73), *range(0x74, 0x79))]
            else:
                patterns = [(0x14, struct.pack("<I", value))]
            for opcode, operand in patterns:
                pattern = bytes([opcode]) + b"." + re.escape(operand)
                for hit in re.finditer(pattern, dex.data, re.DOTALL):
                    pos = hit.start()
                    i = bisect_right(starts, pos) - 1
                    if pos % 2 or i < 0:
                        continue
                    method = methods[i]
                    pc = (pos - starts[i]) // 2
                    if pc < len(method.code_units()[2]) and any(
                        at == pc and k == kind and v == value
                        for at, _, k, v in method.instruction_offsets()
                    ):
                        found.add(method)
        return found


def insns(method):
    """Decode operands in the few Dalvik formats used for object captures."""
    _, _, units = method.code_units()
    for pc, op, kind, value in method.instruction_offsets():
        arg = units[pc] >> 8
        if 0x6e <= op <= 0x72:
            packed = units[pc + 2]
            args = tuple((packed >> (4 * i)) & 15 for i in range(4)) + (arg & 15,)
            args = args[:arg >> 4]
        elif 0x74 <= op <= 0x78:
            start = units[pc + 2]
            args = tuple(range(start, start + arg))
        elif 0x32 <= op <= 0x37 or 0x52 <= op <= 0x5f or op in (1, 4, 7, 0x20, 0x21, 0x23) or 0x7b <= op <= 0x8f or 0xb0 <= op <= 0xd7:
            args = (arg & 15, arg >> 4)
        elif op in (2, 5, 8):
            args = (arg, units[pc + 1])
        elif op in (3, 6, 9):
            args = tuple(units[pc + 1:pc + 3])
        elif op == 0x12:
            args = (arg & 15,)
        else:
            args = (arg,)
        yield pc, op, kind, value, args


def overwrites(row, register):
    _, op, _, _, args = row
    writes = (1 <= op <= 0x0d or 0x12 <= op <= 0x1c or 0x20 <= op <= 0x23
              or 0x2d <= op <= 0x31 or 0x44 <= op <= 0x4a or 0x52 <= op <= 0x58
              or 0x60 <= op <= 0x66 or 0x7b <= op <= 0xe2 or op in (0xfe, 0xff))
    return writes and args[0] == register


def read_before_cast(body, before, reg, ty):
    """Find a direct captured-object read reaching a cast and use in one basic block."""
    cast = False
    for row in reversed(body[:before]):
        _, op, _, ref, args = row
        if 0x28 <= op <= 0x2c or 0x32 <= op <= 0x3d or 0x0e <= op <= 0x11 or op == 0x27:
            break
        if op == 0x1f and args[0] == reg:
            if ref != ty:
                break
            cast = True
        elif overwrites(row, reg):
            if cast and op == 0x54:
                return ref
            break
    return None


def captures(constructor):
    registers, incoming, _ = constructor.code_units()
    this = registers - incoming
    incoming_registers = set(range(this + 1, registers))
    fields = {}
    for row in insns(constructor):
        _, op, _, ref, a = row
        if 0x28 <= op <= 0x2c or 0x32 <= op <= 0x3d or overwrites(row, this):
            raise MissingEvidence("task constructor does not capture parameters linearly")
        if op in (0x59, 0x5b) and a[1] == this and a[0] in incoming_registers:
            position = a[0] - this
            if position in fields or ref in fields.values():
                raise MissingEvidence("ambiguous constructor capture")
            fields[position] = ref
        incoming_registers = {reg for reg in incoming_registers if not overwrites(row, reg)}
    return fields


def task_case(run, tag_field, tag):
    """Select the packed-switch arm using the discriminator stored by the constructor."""
    _, _, units = run.code_units()
    reg = None
    for pc, op, _, value, a in insns(run):
        if op == 0x52 and value == tag_field:
            reg = a[0]
        if op == 0x2b and reg == a[0]:
            def int32(offset):
                v = units[offset] | (units[offset + 1] << 16)
                return v - 2**32 if v >= 2**31 else v
            payload = pc + int32(pc + 1)
            if not 0 <= payload < len(units) - 3 or units[payload] != 0x0100:
                break
            n = units[payload + 1]
            first = int32(payload + 2)
            if not first <= tag < first + n or payload + 4 + n * 2 > len(units):
                break
            starts = [pc + int32(payload + 4 + 2 * i) for i in range(n)]
            begin = starts[tag - first]
            end = min((s for s in starts + [payload, len(units)] if s > begin), default=len(units))
            return [row for row in insns(run) if begin <= row[0] < end]
    raise MissingEvidence("could not resolve captured task discriminator")


def constant_before(body, before, reg):
    """Read the last assignment in this basic block, allowing invoke-range setup moves."""
    for row in reversed(body[:before]):
        op = row[1]
        if 0x28 <= op <= 0x2c or 0x32 <= op <= 0x3d or 0x0e <= op <= 0x11 or op == 0x27:
            break
        if overwrites(row, reg):
            if op in (7, 8, 9):
                reg = row[4][1]
            elif row[2] == "const" and 0x12 <= op <= 0x15:
                return row[3]
            else:
                break
    return None


def text_task_arm(arm, units, point, builder):
    """In the five-argument variant only the null-point branch executes a text search."""
    for i, (_, op, _, ref, args) in enumerate(arm):
        if op != 0x54 or ref != point:
            continue
        for j in range(i + 1, len(arm)):
            pc, test, _, _, operands = arm[j]
            if test == 0x39 and operands == (args[0],):  # if-nez point, location branch
                target = pc + units[pc + 1]
                block = [row for row in arm[j + 1:] if row[0] < target]
                if (not block or block[-1][1] != 0x0e or block[-1][0] + 1 != target
                        or not any(row[1] == 0x54 and row[3] == builder and row[4][1] == args[1]
                                   for row in arm[i + 1:j])):
                    break
                # The caller passed null. Follow that one fallthrough edge when
                # tracing the captured builder through its cast and interface call.
                return arm[i:j] + block
            if test != 0x54 or operands[0] == args[0]:
                break
    raise MissingEvidence("missing null-point branch for recent text search")


def recent(index):
    click = unique(index.anchor("string", "RecentHistorySearchClicked"), "recent click")
    entry = unique((index.methods[c] for c in refs(click, "call") if c in index.methods
                    and len(c[2]) == 3 and c[2][:2] == (STRING, STRING) and c[3] == "V"),
                   "recent text dispatch")
    dispatch = unique((index.methods[c] for c in refs(entry, "call") if c in index.methods
                       and len(c[2]) in (4, 5) and c[2][:2] == (STRING, STRING) and c[3] == "V"
                       and EXECUTE in refs(index.methods[c], "call")), "dispatch to Executor")
    body = list(insns(dispatch))
    has_point = len(dispatch.params) == 5
    if has_point:
        entry_body = list(insns(entry))
        site = unique((i for i, row in enumerate(entry_body) if row[3] == sig(dispatch)), "text history call")
        if (not dispatch.params[4].startswith("L") or entry_body[site][1] not in (0x6e, 0x74)
                or constant_before(entry_body, site, entry_body[site][4][-1]) != 0):
            raise MissingEvidence("recent history entry did not supply a null point")
    origin_reg = dispatch.code_units()[0] - len(dispatch.params) + 3
    origin = unique((v for _, op, _, v, a in body if op == 0x5b and a[0] == origin_reg
                     and v[2] == dispatch.params[3]), "request origin field")
    store_i = unique((i for i, (_, op, _, ref, a) in enumerate(body) if op == 0x5b and ref == origin
                      and a[0] == origin_reg), "origin store")
    if any(overwrites(r, origin_reg) for r in body[:store_i]):
        raise MissingEvidence("click origin was replaced before request construction")
    # The builder captured by the task must own the message receiving the origin.
    instance_register = body[store_i][4][1]
    source_field = read_before_cast(body, store_i, instance_register, origin[0])
    if source_field is None or source_field[1] != "instance":
        raise MissingEvidence("request origin is not stored in the captured builder")
    receiver = max(i for i in range(store_i) if body[i][1] == 0x54 and body[i][3] == source_field
                   and body[i][4][0] == instance_register)
    builder_register = body[receiver][4][1]
    queue_i = unique((i for i, row in enumerate(body) if row[3] == EXECUTE), "executor submission")
    task_register = body[queue_i][4][1]
    _, _, _, ctor, ctor_args = unique((r for r in body[store_i:queue_i] if r[2] == "call"
                                       and r[3][1] == "<init>" and r[4][0] == task_register
                                       and builder_register in r[4][1:]), "enqueued task constructor")
    if ctor not in index.methods or any(p in ("J", "D") for p in ctor[2]):
        raise MissingEvidence("unsupported task constructor prototype")
    fields = captures(index.methods[ctor])
    builder_field = fields.get(ctor_args.index(builder_register, 1))
    int_index = unique((i + 1 for i, p in enumerate(ctor[2]) if p == "I"), "task discriminator")
    tag_reg = ctor_args[int_index]
    ctor_pos = unique((i for i, r in enumerate(body[:queue_i]) if r[3] == ctor and r[4] == ctor_args),
                      "captured task construction")
    if any(overwrites(r, task_register) for r in body[ctor_pos + 1:queue_i]):
        raise MissingEvidence("different task submitted to Executor")
    if any(overwrites(r, builder_register) for r in body[receiver + 1:ctor_pos]):
        raise MissingEvidence("task captures a different request builder")
    tag = constant_before(body, ctor_pos, tag_reg)
    if tag is None or int_index not in fields:
        raise MissingEvidence("task discriminator is not a captured constant")
    run = unique((m for m in index.classes[ctor[0]].methods if m.name in ("run", "call") and not m.params),
                 "enqueued task body")
    arm = task_case(run, fields[int_index], tag)
    if has_point:
        point_reg = origin_reg + 1
        move = unique((r for r in body[store_i:ctor_pos] if r[1] in (7, 8, 9)
                       and r[4][1] == point_reg and r[4][0] in ctor_args[1:]), "captured recent point")
        point = fields.get(ctor_args.index(move[4][0], 1))
        if (not point or point == builder_field or any(overwrites(r, point_reg) for r in body[:ctor_pos])
                or any(overwrites(r, move[4][0]) for r in body[body.index(move) + 1:ctor_pos])):
            raise MissingEvidence("recent point was replaced before capture")
        arm = text_task_arm(arm, run.code_units()[2], point, builder_field)
    # The actual request builder in this arm must be read from the captured field
    # and cast to the parameter consumed by the action call.
    actions = set()
    for i, (_, op, _, c, args) in enumerate(arm):
        if op not in (0x72, 0x78) or len(c[2]) != 2 or c[3] != "V":
            continue
        if builder_field and read_before_cast(arm, i, args[1], c[2][0]) == builder_field:
            actions.add(c)
    action = unique(actions, "task request dispatch")
    displays = {m.owner for m in index.anchor("string", "SearchVeneerImpl.displaySearchResult")}
    impl = unique((index.methods[(owner, *action[1:])] for owner in displays
                   if (owner, *action[1:]) in index.methods and action[0] in index.classes[owner].interfaces),
                  "search action implementation")
    queue = deque([(impl, [sig(impl)])])
    visited, candidates = set(), {}
    while queue:
        method, path = queue.popleft()
        if sig(method) in visited:
            continue
        visited.add(sig(method))
        calls = refs(method, "call")
        factories = {c[3] for c in calls if origin[0] in c[2] and action[2][1] in c[2] and c[3] in index.classes}
        for c in sorted(calls):
            if c not in index.methods:
                continue
            if c[0] == impl.owner and len(path) < 4:
                queue.append((index.methods[c], path + [c]))
            elif len(c[2]) == 1 and c[2][0] in factories and c[3] == "V":
                target = index.methods[c]
                if any(op == 0x5b and f[0] == c[0] and f[2] == c[2][0]
                       for op, kind, f in target.instructions() if kind == "field"):
                    candidates[c] = path + [c]
    execute = unique(candidates, "request execution")
    roles = dict(recent_click=sig(click), recent_dispatch=sig(dispatch), request_origin=origin, execute=execute)
    path = [sig(click), sig(entry), sig(dispatch), origin, ctor, builder_field, sig(run), action, *candidates[execute]]
    return roles, path


def delivery(index, roles, layout):
    execute = index.methods[roles["execute"]]
    request, = execute.params
    proto, _, origin_type = roles["request_origin"]
    active = unique((f for op, k, f in execute.instructions() if k == "field" and op == 0x5b
                     and f[0] == execute.owner and f[2] == request), "outstanding request field")
    callback = unique((m for m in index.anchor("string", "Received response with no outstanding request.")
                       if m.owner == execute.owner and len(m.params) == 3
                       and m.params[1:] == ("Lio/grpc/Status$Code;", "Z") and active in refs(m, "field")),
                      "request completion")
    response = callback.params[0]
    deliver = unique((index.methods[c] for c in refs(callback, "call")
                      if c[0] == execute.owner and c[2] == callback.params + (request,)), "request delivery")
    join = unique((index.methods[c] for c in refs(deliver, "call")
                   if c[0] == execute.owner and c[2] == (request, response)), "request/response pair")
    decode = unique((index.methods[c] for c in refs(join, "call") if c[0] == request and
                     c[2][:2] == (response, "Landroid/app/Application;")), "decode response on request")
    render = unique(index.anchor("string", "SearchListFragment.updateViewModels"), "list rendering")
    list_view = unique((m for m in index.anchor("const", layout) if m.owner == render.owner), "list view")
    populate = unique((c for c in refs(decode, "call") if c[0] in render.params and c[2][:2] ==
                       (response, "Landroid/app/Application;")), "populate list model")
    request_proto = unique((c for c in refs(execute, "call") if c[0] == request and not c[2]
                            and c[3] == proto), "request proto")
    reason = unique((m.owner for m in index.anchor("string", "ENTER_KEY") if m.name == "<clinit>"
                     and "SEARCH_FOR_QUERY_SUGGESTION" in refs(m, "string")), "submit reason enum")
    event = unique(index.methods[roles["recent_click"]].params, "recent click event type")
    submit = unique((m for m in index.methods.values() if m.params == (reason, event) and m.returns == "V"
                     and any(c[2] == (STRING, origin_type, event) for c in refs(m, "call"))),
                    "formal text submit")
    roles = dict(keyboard_submit=sig(submit), active_request=active, request_proto=request_proto,
                 complete=sig(callback), list_model_update=populate, list_render=sig(render))
    return roles, [sig(submit), sig(execute), request_proto, active, sig(callback), sig(deliver), sig(join),
                   sig(decode), populate, sig(render), sig(list_view)]


def card(index):
    formatters = {sig(m) for m in index.anchor("string", "%.6f,%.6f")
                  if any(c[:2] == (STRING, "format") for c in refs(m, "call"))}
    fallback = unique((m for m in index.anchor("string", "Dropped pin")
                       if refs(m, "call") & formatters and not m.params and m.returns == STRING),
                      "coordinate fallback")
    row = unique((f for op, kind, f in fallback.instructions() if kind == "field" and op == 0x54
                  and f[0] != fallback.owner and f[2] == STRING), "result row title")
    header = unique((m.owner for m in index.anchor("string", "PlacesheetHeaderViewModelImpl")), "sheet header")
    header_calls = set()
    for m in index.classes[header].methods:
        if m.returns == STRING:
            header_calls.update(refs(m, "call"))
    sheet = unique((index.methods[c] for c in header_calls if c in index.methods and c[0] == fallback.owner
                    and not c[2] and c[3] == STRING and sig(fallback) in refs(index.methods[c], "call")),
                   "sheet title getter")
    toolbar = unique((m for m in index.classes[fallback.owner].methods if m.params == ("Z",)
                      and m.returns == STRING and sig(fallback) in refs(m, "call")
                      and refs(m, "call") & formatters), "display name getter")
    fields = []
    copies = []
    for getter in (sheet, toolbar):
        field = next((v for op, kind, v in getter.instructions() if op == 0x54 and v[2] == STRING), None)
        if field is None:
            raise MissingEvidence("missing preferred string field")
        fields.append(field)
        found = set()
        for m in index.classes[fallback.owner].methods:
            if m.params or not m.returns.startswith("L") or m.returns in (STRING, fallback.owner):
                continue
            previous = None
            for _, op, _, ref, a in insns(m):
                if (op == 0x5b and ref[2] == STRING and ref[0] == m.returns
                        and previous == a[0]):
                    found.add((sig(m), ref))
                previous = a[0] if op == 0x54 and ref == field else None
        copies.append(unique(found, "title copied into place builder"))
    if fields[0] == fields[1] or copies[0][0] != copies[1][0] or copies[0][1] == copies[1][1]:
        raise MissingEvidence("place title fields do not have distinct copy paths")
    roles = dict(card_title=sig(sheet), toolbar_title=sig(toolbar), card_builder_field=copies[0][1],
                 toolbar_builder_field=copies[1][1], row_title=row)
    caller = unique((sig(m) for m in index.classes[header].methods if m.returns == STRING
                     and sig(sheet) in refs(m, "call")), "sheet title caller")
    return roles, [caller, sig(sheet), fields[0], sig(fallback), row,
                   unique(refs(fallback, "call") & formatters, "coordinate formatter"), sig(toolbar),
                   fields[1], copies[0][0], copies[0][1], copies[1][1]]


def analyze(paths):
    paths = apk_paths(paths)
    index = Index(paths)
    resources = resource_names(paths)
    digests = []
    for apk in paths:
        with apk.open("rb") as stream:
            digest = hashlib.sha256()
            for chunk in iter(lambda: stream.read(1024 * 1024), b""):
                digest.update(chunk)
            digests.append(digest.hexdigest())
    report = {"schema": 1, "apk_sha256": sorted(digests),
              "roles": {}, "chains": {}, "resource_references": {}, "issues": [], "adapter_issues": []}
    for name, fn in (("recent", recent), ("card", card), ("selected_pin", selected_pin)):
        try:
            roles, chain = fn(index)
            if name == "recent":
                recent_roles = roles
            report["roles"].update({k: descriptor(v) for k, v in roles.items()})
            report["chains"][name] = [descriptor(v) for v in chain]
            if name == "card":
                witness, evidence = place_identity(index, chain, roles["row_title"][0])
                report["roles"].update({k: descriptor(v) for k, v in witness.items()})
                report["chains"]["place_identity"] = [descriptor(v) for v in evidence]
        except MissingEvidence as error:
            report["issues"].append(f"{name}: {error}")
    layout = next((rid for rid, name in resources.items() if name == "id/search_list_layout"), None)
    if "recent" in report["chains"] and layout is not None:
        try:
            delivery_roles, chain = delivery(index, recent_roles, layout)
            report["roles"].update({k: descriptor(v) for k, v in delivery_roles.items()})
            report["chains"]["delivery"] = [descriptor(v) for v in chain]
            request_proto = delivery_roles["request_proto"]
            predicate = request_predicate(index.classes[request_proto[0]], index.classes, request_proto)
            if predicate is not None:
                ref = descriptor(sig(predicate))
                report["roles"]["plain_text_predicate"] = ref
                report["chains"]["plain_text"] = [ref]
            else:
                report["adapter_issues"].append("no unique native four-clause text request predicate")
        except MissingEvidence as error:
            report["issues"].append(f"delivery: {error}")
    elif layout is None:
        report["issues"].append("delivery: search list layout missing")
    try:
        identity_roles, chain = identity_context(index)
        report["roles"].update({k: descriptor(v) for k, v in identity_roles.items()})
        report["chains"]["identity"] = [descriptor(v) for v in chain]
    except ValueError as error:
        report["adapter_issues"].append(f"coordinate identity: {error}")
    for rid, name in resources.items():
        if name in ("id/business_place_card", "id/search_list_layout", "id/search_omnibox_edit_text",
                    "id/typed_suggest_container"):
            report["resource_references"][name] = sorted(descriptor(sig(m)) for m in index.anchor("const", rid))
    report["status"] = "incomplete" if report["issues"] else "complete"
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apks", type=Path, nargs="+", help="base and splits, or a directory containing them")
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    report = analyze(args.apks)
    output = json.dumps(report, indent=2, sort_keys=True) + "\n"
    if args.output:
        args.output.write_text(output, encoding="utf-8")
    else:
        print(output, end="")
    return int(report["status"] != "complete")


if __name__ == "__main__":
    # Helpers importing the shared DEX definitions must raise this module's MissingEvidence.
    sys.modules.setdefault("relations", sys.modules[__name__])
    try:
        raise SystemExit(main())
    except (OSError, ValueError, zipfile.BadZipFile) as error:
        sys.exit(f"Could not analyze Maps APKs: {error}")
