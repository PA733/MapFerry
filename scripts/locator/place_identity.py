"""Relate the place picked in a Maps suggestion to the place used by the visible sheet header."""
STRING = "Ljava/lang/String;"


def equal_halves(method, owner):
    """Check that mismatching either 64-bit component returns false."""
    count, incoming, units = method.code_units()
    if incoming != 2:
        return None
    body = list(method.instruction_offsets())
    ops = [op for _, op, _, _ in body]
    if ops != [0x20, 0x12, 0x38, 0x1f, 0x53, 0x53, 0x31, 0x39,
               0x53, 0x53, 0x31, 0x39, 0x12, 0x0f]:
        return None
    pcs = [pc for pc, _, _, _ in body]
    def arg(i):
        return units[pcs[i]] >> 8
    this, other = count - 2, count - 1
    result = arg(1) & 15
    if not (body[0][3] == body[3][3] == owner and arg(0) >> 4 == arg(3) == other
            and arg(0) & 15 == arg(2) and body[1][3] == 0 and body[12][3] == 1
            and arg(12) & 15 == result == arg(13)):
        return None
    keys = set()
    for i in (4, 8):
        f = body[i][3]
        a, b = arg(i), arg(i + 1)
        pair = units[pcs[i + 2] + 1]
        if not (f == body[i + 1][3] and f[0] == owner and f[2] == "J"
                and {a >> 4, b >> 4} == {this, other}
                and pair & 255 == a & 15 and pair >> 8 == b & 15
                and arg(i + 2) == arg(i + 3)):
            return None
        keys.add(f)
    if len(keys) == 2 and all(pcs[i] + units[pcs[i] + 1] == pcs[-1] for i in (2, 7, 11)):
        return keys
    return None


def place_identity(index, card_chain, row_type):
    if __package__:
        from .relations import MissingEvidence, refs, sig, unique
    else:
        from relations import MissingEvidence, refs, sig, unique

    selected = unique(index.anchor("string", "Invalid feature_id in place_details_request_template: %s"),
                      "suggestion feature identifier parser")
    reads = [f for op, k, f in selected.instructions() if op == 0x54]
    if (len(reads) != 4 or reads[0][0] != selected.owner or reads[-1][2] != STRING
            or any(a[2] != b[0] for a, b in zip(reads, reads[1:]))):
        raise MissingEvidence("feature ID is not a direct field path through the selected suggestion")
    id_type = selected.returns
    parser = unique((m for m in refs(selected, "call")
                     if m[2:] == ((STRING,), id_type) and m[0] == id_type), "feature ID conversion")
    header_ref, title_ref = card_chain[:2]
    header = index.methods[header_ref]
    model = index.classes[title_ref[0]]
    owner_field = unique((f for op, k, f in header.instructions()
                          if op == 0x54 and f[0] == header.owner and f[2] == model.name),
                         "place sheet header's model")
    final_id = unique(((f.owner, f.name, f.type) for f in model.fields
                       if f.access & 0x10 and not f.access & 0x8 and f.type == id_type),
                      "place model's feature ID")
    ctor = unique((m for m in model.methods if m.name == "<init>" and
                   any(op == 0x5b and f == final_id for op, k, f in m.instructions())),
                  "place model identity assignment")
    getter = unique((index.methods[c] for c in refs(ctor, "call") if c[0] == model.name
                     and c[2:] == ((), id_type)), "row-backed feature getter")
    candidates = set()
    for call in refs(getter, "call"):
        if call not in index.methods or call[0] != model.name or call[2]:
            continue
        wrapper_get = index.methods[call]
        if not any(f[0] == row_type for f in refs(wrapper_get, "field")):
            continue
        for c in refs(wrapper_get, "call"):
            if c in index.methods and c[0] == c[3] == wrapper_get.returns and parser in refs(index.methods[c], "call"):
                candidates.add(c)
    decode = unique(candidates, "row uses the same Maps feature ID parser as the suggestion")
    valid = unique((c for c in refs(index.methods[decode], "call") if c[0] == id_type
                    and c[2:] == ((id_type,), "Z")), "nonzero feature ID check")
    equals = (id_type, "equals", ("Ljava/lang/Object;",), "Z")
    member = index.methods.get(equals)
    if member is None:
        raise MissingEvidence("feature ID equality undefined")
    halves = equal_halves(member, id_type)
    valid_code = list(index.methods[valid].instructions())
    if (not halves or not any(op == 0x53 and f in halves for op, _, f in valid_code)
            or not any(k == "const" and v == 0 for _, k, v in valid_code)):
        raise MissingEvidence("feature ID value or validity comparison changed")
    roles = dict(zip(("place_presenter_row", "place_row_payload", "place_payload_template",
                      "place_template_feature"), reads))
    roles.update(place_feature_parse=parser, place_feature_valid=valid, place_feature_equals=equals,
                 place_header_title=header_ref, place_header_model=owner_field, place_model_feature=final_id)
    return roles, [sig(selected), *reads, parser, valid, equals, header_ref, owner_field,
                   sig(ctor), final_id, sig(getter), decode]
