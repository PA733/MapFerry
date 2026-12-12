"""Relocate typed operands in matching neighborhoods of paired consumer classes."""
from collections import defaultdict


def _type_map(known):
    def canonical(desc):
        if desc.startswith("["):
            return "[" + canonical(desc[1:])
        if desc.startswith("L") and "/" not in desc:
            return known.get(desc, "?")
        return desc
    return canonical


def _tokens(code, typ, resources):
    for op, kind, value in code:
        if kind in ("field", "call"):
            owner, name, *signature = value
            name = name if "/" in owner or name.startswith("<") else ""
            if kind == "field":
                yield (op, typ(owner), name, typ(signature[0]))
            else:
                params, ret = signature
                yield (op, typ(owner), name, tuple(map(typ, params)), typ(ret))
        elif kind == "type":
            yield (op, typ(value))
        elif kind == "const":
            yield (op, resources.get(value, value))
        else:
            yield (op, value)


def _allocated(code, i, pcs, units):
    if i < 3:
        return False
    new, literal, call, store = code[i-3:i+1]
    if (new[0] != 0x22 or store[0] != 0x69 or not 0x12 <= literal[0] <= 0x15
            or call[0] not in (0x70, 0x76) or call[2] != (new[2], "<init>", ("I",), "V")
            or store[2][2] != new[2]):
        return False
    allocation = units[pcs[i-3]] >> 8
    argument = units[pcs[i-2]] >> 8
    if literal[0] == 0x12:
        argument &= 15
    start = pcs[i-1]
    if call[0] == 0x70:
        operands = units[start+2]
        receiver, value = operands & 15, (operands >> 4) & 15
    else:
        receiver = units[start+2]
        value = receiver + 1
    return allocation == receiver == units[pcs[i]] >> 8 and argument == value and receiver != value


def _windows(code, tokens, i, pcs, units):
    # Prefer a long exact neighborhood. One-sided windows survive unrelated
    # edits on the other side. A short allocation/constructor case binds a
    # generated enum field to the literal passed to its initializer.
    if (i >= 3 and code[i][0] == 0x69 and code[i-3][0] == 0x22
            and code[i-2][1] == "const" and code[i-1][1] == "call"):
        if _allocated(code, i, pcs, units):
            yield ("allocated constant", *tokens[i-3:i+1])
        return
    for before, after in ((6, 6), (9, 0), (0, 9)):
        if i < before or i + after >= len(tokens):
            continue
        window = tokens[i-before:i+after+1]
        if len(set(window)) >= 5:
            yield (before, after, *window)


def _sites(cls, typ, resources, interesting, include_neighbors):
    values = defaultdict(set)
    for m in cls.methods:
        if not m.code_offset:
            continue
        decoded = list(m.instruction_offsets())
        code = [entry[1:] for entry in decoded]
        relevant = [i for i, (_, kind, ref) in enumerate(code)
                    if kind in ("field", "call") and (kind, ref[0]) in interesting]
        if not relevant:
            continue
        tokens = list(_tokens(code, typ, resources))
        pcs = [entry[0] for entry in decoded]
        _, _, units = m.code_units()
        scope = (m.access, m.name if m.name.startswith("<") else "",
                 tuple(map(typ, m.params)), typ(m.returns))
        for i in relevant:
            for w in _windows(code, tokens, i, pcs, units):
                key = (scope, w)
                if include_neighbors is None or key in include_neighbors:
                    values[key].add(code[i][2])
    return values


def result_layer(program, renderer, limit):
    """Bind the layer by its constructor, independently of editor-related R8 merges."""
    matches = [c.name for c in program.values() if any(
        m.name == "<init>" and m.params == (renderer, limit) for m in c.methods)
        and _layer_constructor(program, c.name, renderer, limit)]
    return matches[0] if len(matches) == 1 else None


def _layer_constructor(program, owner, renderer, limit):
    # Maps stores several unrelated R8-merged roles in the same three Object
    # fields. Only the constructor used by the result layer defines their role
    # as (row list, renderer, limit). Track its actual values into this object.
    if owner not in program:
        return {}
    methods = [m for m in program[owner].methods if m.name == "<init>" and m.params == (renderer, limit)]
    if len(methods) != 1:
        return {}
    method = methods[0]
    size, incoming, units = method.code_units()
    if incoming != 3:
        return {}
    self_reg = size - incoming
    sources = {self_reg: "this", self_reg+1: "renderer", self_reg+2: "limit"}
    stores = {}
    for pc, op, kind, ref in method.instruction_offsets():
        a = units[pc] >> 8
        if op in (0x07, 0x08, 0x09):
            if op == 0x07:
                dest, src = a & 15, a >> 4
            elif op == 0x08:
                dest, src = a, units[pc+1]
            else:
                dest, src = units[pc+1], units[pc+2]
            sources[dest] = sources.get(src)
        elif op == 0x22 and ref == "Ljava/util/ArrayList;":
            sources[a] = "uninitialized rows"
        elif op in (0x70, 0x76):
            receiver = units[pc+2] & 15 if op == 0x70 else units[pc+2]
            source = sources.get(receiver)
            if source == "uninitialized rows" and ref == ("Ljava/util/ArrayList;", "<init>", (), "V"):
                sources[receiver] = "rows"
            elif source != "this" or ref != ("Ljava/lang/Object;", "<init>", (), "V"):
                return {}
        elif op == 0x5b:
            source = sources.get(a & 15)
            if (sources.get(a >> 4) != "this" or source not in ("rows", "renderer", "limit")
                    or source in stores or ref[0] != owner or ref in stores.values()):
                return {}
            stores[source] = ref
        elif op != 0x0e:
            return {}
    return stores if len(stores) == 3 else {}


def suggest(programs, bodies, names, pending_fields, pending_methods):
    """Return unambiguous field and method operands supported by matched sites."""
    pending = pending_fields | pending_methods
    interesting = {("field", ref[0]) for ref in pending_fields}
    interesting.update(("call", ref[0]) for ref in pending_methods)
    target_owners = {(kind, names[owner]) for kind, owner in interesting if owner in names}
    if not target_owners:
        return {}, {}
    left_type = _type_map({old: old for old in names})
    right_type = _type_map({new: old for old, new in names.items()})
    left, right = programs
    forward, reverse = defaultdict(set), defaultdict(set)
    for old, new in names.items():
        a = _sites(left[old], left_type, bodies[0].resources, interesting, None)
        wanted = {k for k, refs in a.items() if len(refs) == 1 and refs <= pending}
        if not wanted:
            continue
        b = _sites(right[new], right_type, bodies[1].resources, target_owners, wanted)
        for k, refs in b.items():
            if len(refs) == 1:
                src, dst = next(iter(a[k])), next(iter(refs))
                if names.get(src[0]) == dst[0]:
                    forward[src].add(dst)
                    reverse[dst].add(src)
    matches = {src: dst for src, hits in forward.items() if len(hits) == 1
               for dst in hits if len(reverse[dst]) == 1}
    layer = ("Lalwk;", "Lawnc;", "Lcqwn;")
    if all(owner in names for owner in layer) and any(ref[0] == layer[0] for ref in pending_fields):
        old_roles = _layer_constructor(left, *layer)
        new_roles = _layer_constructor(right, *(names[owner] for owner in layer))
        # Generic matches can come from an unrelated role of the merged class.
        matches = {src: dst for src, dst in matches.items() if src[0] != layer[0] or src not in pending_fields}
        if old_roles and new_roles:
            matches.update((old_roles[role], new_roles[role]) for role in old_roles
                           if old_roles[role] in pending_fields)
    return ({k: v for k, v in matches.items() if k in pending_fields},
            {k: v for k, v in matches.items() if k in pending_methods})
