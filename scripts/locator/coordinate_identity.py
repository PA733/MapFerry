"""Recover the coordinate-only place identity constructed when a card has no merchant identifier."""


def identity_context(index):
    # Import locally because relations owns the index, decoded registers and
    # common descriptor helpers and calls this optional contract check.
    if __package__:
        from .relations import insns, refs, sig, unique
    else:
        from relations import insns, refs, sig, unique

    args_text = unique((m for m in index.anchor("string", "Args(entryPoint=")
                        if {", latLng=", ", placeIdentifier="} <= refs(m, "string")), "place arguments")
    carrier = index.classes[args_text.owner]
    constructor = unique((m for m in carrier.methods if m.name == "<init>" and len(m.params) >= 3),
                         "coordinate/identifier argument carrier")
    coordinate, identifier = constructor.params[1:3]
    fields = refs(args_text, "field")
    point_field = unique((f for f in fields if f[0] == carrier.name and f[2] == coordinate), "argument coordinates")
    id_field = unique((f for f in fields if f[0] == carrier.name and f[2] == identifier), "argument identifier")
    consumer = unique((m for m in index.anchor("string", "The place id is not normalized")
                       if {point_field, id_field} <= refs(m, "field")
                       and "Could not parse place id into a proto" in refs(m, "string")),
                      "coordinate-only place identifier consumer")

    body = list(insns(consumer))
    _, _, units = consumer.code_units()
    candidates = []
    for i, (pc, op, _, call, regs) in enumerate(body):
        if op not in (0x70, 0x76) or call[1:] != ("<init>", ("D", "D", "I"), "V") or len(regs) != 6 or i < 4:
            continue
        alloc, lat, lon, size = body[i - 4:i]
        if not (alloc[1] == 0x22 and alloc[3] == call[0] and alloc[4] == (regs[0],)
                and lat[1] == lon[1] == 0x53 and lat[3][0] == lon[3][0] and lat[3] != lon[3]
                and lat[3][2] == lon[3][2] == "D" and lat[4][1] == lon[4][1]
                and lat[4][0] == regs[1] and lon[4][0] == regs[3]
                and size[2] == "const" and size[3] == 12 and size[4] == (regs[5],)):
            continue
        # An existing placeIdentifier bypasses this entire coordinate builder.
        for j, (_, id_op, _, field, operands) in enumerate(body[:i - 1]):
            if id_op != 0x54 or field != id_field:
                continue
            branch_pc, branch_op, _, _, branch_registers = body[j + 1]
            if branch_op != 0x39 or branch_registers != operands[:1]:
                continue
            delta = units[branch_pc + 1]
            target = branch_pc + (delta if delta < 0x8000 else delta - 0x10000)
            if target <= pc:
                continue
            block = [row for row in body[j + 2:] if row[0] < target]
            point_reads = [r for r in block if r[1] == 0x54 and r[3] == point_field and r[0] < pc]
            serialize = [r for r in block if r[2] == "call" and r[3][1:] == ("toByteArray", (), "[B")
                         and r[0] > pc]
            # The dword pair is decoded back to coordinates before serializing
            # the normalized place ID. Later code stores the produced identifier.
            decodes = [r for r in block if r[0] > pc and r[2] == "call" and r[3][0] == call[0]
                       and not r[3][2] and r[3][3].startswith("L") and r[4] == (regs[0],)]
            if len(point_reads) == len(serialize) == len(decodes) == 1:
                decoded = decodes[0]
                getters = {r[3] for r in block if decoded[0] < r[0] < serialize[0][0]
                           and r[2] == "call" and r[3][0] == decoded[3][3] and r[3][2:] == ((), "D")}
                if len(getters) == 2:
                    candidates.append((call, decoded[3], serialize[0][3]))
    codec, to_cell, serialize = unique(candidates, "12-digit coordinate identity")
    return {"coordinate_identity_ctor": codec}, [sig(args_text), sig(consumer), id_field, point_field,
                                                codec, to_cell, serialize]
