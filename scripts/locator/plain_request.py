"""Recognize the host's composite plain-text request predicate, including branch direction."""
from itertools import product


def request_predicate(request_cls, classes, request_proto_ref):
    """Return a unique pure four-clause guard. Old requests only have the constituent predicates."""
    def definition(ref):
        owner, name, args, ret = ref
        if owner in classes:
            return next((m for m in classes[owner].methods if (m.name, m.params, m.returns)
                         == (name, args, ret)), None)
        return None

    options = []
    for method in request_cls.methods:
        if method.params or method.returns != "Z" or method.access & 8:
            continue
        operations = list(method.instructions())
        if (0x15, "const", 0x40000000) not in operations:
            continue
        calls = [v for _, k, v in operations if k == "call"]
        if request_proto_ref not in calls:
            continue
        helpers = [definition(c) for c in calls if c[3] == "Z"]
        if len(helpers) != 3 or None in helpers:
            continue
        if _checks(method, helpers, request_proto_ref):
            options.append(method)
    return options[0] if len(options) == 1 else None


def _checks(method, helpers, proto_getter):
    # Evaluate all four inputs against the target's branch instructions. Reject
    # extra operations, unrecognized calls, wrong receiver, and register reuse.
    proto_type = proto_getter[3]
    bodies = {}
    for m in [method, *helpers]:
        _, _, units = m.code_units()
        if len(units) > 100:
            return False
        instructions = list(m.instruction_offsets())
        steps = {pc: (op, units[pc] >> 8, v, instructions[i+1][0] if i+1 < len(instructions) else -1)
                 for i, (pc, op, _, v) in enumerate(instructions)}
        bodies[(m.owner, m.name, m.params, m.returns)] = (m, steps, units)
    guard = (method.owner, method.name, (), "Z")
    calls = [v for _, k, v in method.instructions() if k == "call"]
    text_calls = [c for c in calls if c[0] == method.owner and c[2:] == ((), "Ljava/lang/String;")]
    if len(text_calls) != 1:
        return False

    class Unknown(Exception):
        pass

    def evaluate(ref, receiver, depth):
        if depth > 1 or ref not in bodies:
            raise Unknown
        m, steps, units = bodies[ref]
        count, incoming, _ = m.code_units()
        if incoming != 1:
            raise Unknown
        regs = {count - 1: receiver}
        pc = 0
        last = None
        for _ in range(len(steps)):
            if pc not in steps:
                raise Unknown
            op, arg, value, next_pc = steps[pc]
            if op in (0x6e, 0x71, 0x72):
                if arg >> 4 != 1:
                    raise Unknown
                obj = regs[units[pc + 2] & 15]
                if value == proto_getter and obj == "request":
                    last = "proto"
                elif value == text_calls[0] and obj == "request":
                    last = text
                elif value == ("Ljava/lang/String;", "isEmpty", (), "Z") and obj in ("", "keyword"):
                    last = int(not obj)
                elif value[1:] == ("size", (), "I") and obj == "list":
                    last = entries
                else:
                    last = evaluate(value, obj, depth + 1)
            elif op in (0x0a, 0x0c):
                regs[arg] = last
            elif op in (0x52, 0x54):
                dest, source = arg & 15, regs[arg >> 4]
                if source == "proto" and value[0] == proto_type:
                    regs[dest] = flags if op == 0x52 else "list"
                elif source == "request" and value[0] == method.owner and op == 0x54:
                    regs[dest] = "place" if place else 0
                else:
                    raise Unknown
            elif op in (0x12, 0x15):
                regs[arg & 15 if op == 0x12 else arg] = value
            elif op == 0xb5:
                regs[arg & 15] &= regs[arg >> 4]
            elif op in (0x38, 0x39, 0x3d):  # if-eqz, if-nez, if-lez
                obj = regs[arg]
                # Empty Java String is a non-null object.
                zero = obj == 0 or obj is None
                branch = (zero if op == 0x38 else not zero if op == 0x39 else obj <= 0)
                if branch:
                    next_pc = pc + units[pc + 1]
            elif op == 0x28:
                next_pc = pc + arg
            elif op == 0x0f:
                return regs[arg]
            else:
                raise Unknown
            pc = next_pc
        raise Unknown

    try:
        for entries, text, flags, place in product((0, 1), (None, "", "keyword"),
                                                   (0, 0x40000000, 0xbfffffff, 0xffffffff), (False, True)):
            expected = not entries and bool(text) and not (flags & 0x40000000) and not place
            if evaluate(guard, "request", 0) != int(expected):
                return False
    except (Unknown, KeyError, TypeError, IndexError):
        return False
    return True
