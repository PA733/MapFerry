"""Recover the per-request subscriber read by Maps when committing a response."""

if __package__:
    from .relations import MissingEvidence, descriptor, insns, unique
else:
    from relations import MissingEvidence, descriptor, insns, unique


def request_listener(ix, request):
    status = "Lio/grpc/Status$Code;"
    marker = "Ignoring searchComplete response, no listener set"
    matches = []
    for method in ix.classes[request].methods:
        if method.params != (status,) or method.returns != "V" or not method.code_offset:
            continue
        body = list(insns(method))
        if len(body) < 5 or not any(kind == "string" and value == marker for _, _, kind, value, _ in body):
            continue
        registers, incoming, units = method.code_units()
        this = registers - incoming
        _, op, _, field, args = body[0]
        if op != 0x54 or field[0] != request or args[1] != this:
            continue
        subscriber = args[0]
        pc, op, _, _, args = body[1]
        if op != 0x39 or args != (subscriber,):  # if-nez subscriber
            continue
        attached = pc + units[pc + 1]
        path = [r for r in body if r[0] >= attached]
        if not path or path[0][0] != attached or path[0][1] != 0x39 or path[0][4] != (this + 1,):
            continue
        failed = attached + units[attached + 1]
        success = next((r for r in path[1:] if r[0] < failed and r[2] == "call"), None)
        error = next((r for r in path if r[0] == failed), None)
        def notification(row, params, expected):
            return (row is not None and row[1] in (0x72, 0x78) and row[3][0] == field[2]
                    and row[3][2:] == (params, "V") and row[4] == expected)
        if notification(success, (request,), (subscriber, this)) and notification(
                error, (request, status), (subscriber, this, this + 1)):
            matches.append(field)
    binding = unique(matches, "nullable request completion subscriber")
    if binding[2] not in ix.classes or not (ix.classes[binding[2]].access & 0x200):
        raise MissingEvidence("request completion subscriber is not an interface")
    return {"listenerField": descriptor(binding)}
