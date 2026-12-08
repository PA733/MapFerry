"""Identify the map marker caption and place-ID codec independently of R8 utility-class merging."""

STRING = "Ljava/lang/String;"
BUILDER = "Ljava/lang/StringBuilder;"
CAPTION = ("Lakvv;", "dH", (STRING, STRING, "Lcnrb;"), "V")
DECODE = ("Lcdso;", "a", (STRING,), "Lcoku;")


def method_ref(m):
    return m.owner, m.name, m.params, m.returns


def caption(method, types):
    builder = types.get("Lcnrb;")
    if not builder or method.params != (STRING, STRING, builder) or method.returns != "V":
        return False
    code = list(method.instructions())
    # The host combines the marker's title and address with one space, then sets
    # the generated message extension holding that spoken caption.
    append = [r[2] for _, kind, r in code if kind == "call" and r[:2] == (BUILDER, "append")]
    calls = [r for _, kind, r in code if kind == "call"]
    return (append == [(STRING,), ("C",), (STRING,)] and (0x13, "const", 32) in code
            and any(r[0] == builder and r[3] == "Ljava/lang/Object;" and len(r[2]) == 1 for r in calls)
            and any(r[0] == builder and r[2][1:] == ("Ljava/lang/Object;",) and r[3] == "V" for r in calls)
            and any(op == 0x5b and kind == "field" and r[2] == STRING for op, kind, r in code)
            and any(r[1] == "copyOnWrite" and r[2:] == ((), "V") for r in calls))


def decoder(method, types):
    olc = types.get("Lcndb;")
    if not olc or method.params != (STRING,) or not method.returns.startswith("L"):
        return False
    code = list(method.instructions())
    # A 13-character formatted Open Location Code takes the coordinate path.
    # Other strings go through the serialized place-ID parser and normalization.
    return ((0x22, "type", olc) in code and (0x13, "const", 13) in code
            and any(k == "call" and v == (olc, "<init>", (STRING,), "V") for _, k, v in code)
            and any(k == "call" and v[:2] == (STRING, "length") for _, k, v in code)
            and any(op == 0x5a and k == "field" and v[2] == "D" for op, k, v in code)
            and {v for _, k, v in code if k == "string"} >=
                {"The place id is not normalized", "Could not parse place id into a proto"})


def locate_utilities(programs, bodies, names):
    """Return exact DEX reference pairs only after unique semantic matches on both APK sets."""
    reference, target = programs
    # Check uniqueness across all host classes, since these methods may move
    # into or out of shared utility owners after shrinking.
    identity = {old: old for old in ("Lcnrb;", "Lcndb;")}
    results = {}
    for key, predicate in ((CAPTION, caption), (DECODE, decoder)):
        matches = []
        for program, mapping in ((reference, identity), (target, names)):
            options = [m for c in program.values() for m in c.methods
                       if (m.access & 0x09) == 0x09 and m.code_offset and predicate(m, mapping)]
            if len(options) != 1:
                break
            matches.append(options[0])
        if len(matches) != 2 or method_ref(matches[0]) != key:
            continue
        # This caption builder has no diagnostic strings. After matching its
        # role, also require the same normalized instruction and operand order.
        if key == CAPTION and bodies[0].signature(matches[0]) != bodies[1].signature(matches[1]):
            continue
        results[key] = method_ref(matches[1])
    return results
