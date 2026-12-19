#!/usr/bin/env python3
"""Recover candidate Maps reflection bindings from a known and an updated APK set."""
import argparse
from collections import defaultdict
from functools import lru_cache
from hashlib import blake2b, sha256
import json
from pathlib import Path
import sys
import tempfile
import zipfile

if __package__:
    from .class_anchors import discover
    from .dex import apk_paths, iter_classes
    from .member_anchors import result_layer, suggest
    from .plain_request import request_predicate
    from .resources import resource_names
    from .search_contract import RECENT, RECENT_POINT, SUGGEST, SUGGEST_COMPACT, target_contract
    from .utility_roles import locate_utilities
else:
    from class_anchors import discover
    from dex import apk_paths, iter_classes
    from member_anchors import result_layer, suggest
    from plain_request import request_predicate
    from resources import resource_names
    from search_contract import RECENT, RECENT_POINT, SUGGEST, SUGGEST_COMPACT, target_contract
    from utility_roles import locate_utilities

PRIMITIVES = dict(zip("VZBCSIJFD", "void boolean byte char short int long float double".split()))


def java(desc):
    if desc.startswith("["):
        return java(desc[1:]) + "[]"
    return PRIMITIVES[desc] if desc in PRIMITIVES else desc[1:-1].replace("/", ".")


def descriptor(name):
    if name.endswith("[]"):
        return "[" + descriptor(name[:-2])
    for code, primitive in PRIMITIVES.items():
        if name == primitive:
            return code
    return "L" + name.replace(".", "/") + ";"


def method_key(method, owner):
    return f"{owner}#{method.name}({','.join(map(java, method.params))})"


def category(ty):
    if ty.startswith("["):
        return "[" + category(ty[1:])
    # Maps' repackaged host symbols have no Java package. Stable library and
    # Android API names form external type anchors.
    return "L?" if ty.startswith("L") and "/" not in ty else ty


def shape(method, typ):
    kind = method.name if method.name.startswith("<") else ""
    return method.access, kind, tuple(map(typ, method.params)), typ(method.returns)


def declarations(cls, typ):
    return (cls.access, typ(cls.superclass), tuple(sorted(map(typ, cls.interfaces))),
            tuple(sorted((f.access, typ(f.type)) for f in cls.fields)),
            tuple(sorted(shape(m, typ) for m in cls.methods)))


def color_round(programs, colors):
    # Joint interning gives identical labels on both sides with no dependency
    # on the order of classes, declarations, dex files or split APKs.
    intern = {}
    result = []
    for prog, prior in zip(programs, colors):
        @lru_cache(None)
        def typ(ty):
            if ty.startswith("["):
                return "[" + typ(ty[1:])
            coarse = category(ty)
            if coarse == "L?" and ty in prior:
                return str(prior[ty])
            return coarse

        result.append({owner: intern.setdefault(declarations(cls, typ), len(intern))
                       for owner, cls in prog.items()})
        typ.cache_clear()
    return result


def coarse_ref(kind, value, owner, resources):
    if kind == "call":
        cls, name, params, ret = value
        name = name if "/" in cls or name.startswith("<") else ""
        return category(cls), name, tuple(map(category, params)), category(ret)
    if kind == "field":
        cls, name, ty = value
        return category(cls), name if "/" in cls else "", category(ty)
    if kind == "type":
        return category(value)
    if kind == "string" and value == java(owner):
        return "<owner>"
    if kind == "const" and value in resources:
        return ("resource", resources[value])
    return value


class Bodies:
    def __init__(self, resources):
        self.resources = resources
        self.cache = {}

    def signature(self, m):
        if m not in self.cache:
            stream = [(op, coarse_ref(kind, value, m.owner, self.resources))
                      for op, kind, value in m.instructions()]
            digest = blake2b(repr(stream).encode("utf-8", "backslashreplace"), digest_size=16).digest()
            self.cache[m] = (len(stream), digest)
        return self.cache[m]

    def substantial(self, cls):
        return {sig for m in cls.methods if (sig := self.signature(m))[0] >= 8}


def by_value(mapping):
    groups = defaultdict(list)
    for k, value in mapping.items():
        groups[value].append(k)
    return groups


def unique_pairs(pairs):
    """Discard conflicts in either direction instead of depending on iteration order."""
    forward, reverse = defaultdict(set), defaultdict(set)
    for left, right in pairs:
        forward[left].add(right)
        reverse[right].add(left)
    return {left: right for left, candidates in forward.items() if len(candidates) == 1
            for right in candidates if len(reverse[right]) == 1}


def pair_methods(a, b, bodies):
    """Exact normalized bodies inside an already paired declaring class."""
    index = []
    for cls, body in zip((a, b), bodies):
        index.append(by_value({m: (shape(m, category), body.signature(m))
                               for m in cls.methods if m.code_offset}))
    for key, members in index[0].items():
        others = index[1].get(key, ())
        if len(members) == len(others) == 1:
            yield members[0], others[0]


def edges(m1, m2):
    # These methods already have identical instruction fingerprints, including
    # the kind and type shape of each operand. Preserve positional identity of
    # the receiver, argument, result and accessed field on each instruction.
    yield "type", m1.returns, m2.returns
    for a, b in zip(m1.params, m2.params):
        yield "type", a, b
    for (_, kind, a), (_, _, b) in zip(m1.instructions(), m2.instructions()):
        if kind == "type":
            yield kind, a, b
        elif kind == "field":
            yield "type", a[0], b[0]
            yield "type", a[2], b[2]
            yield "field", a, b
        elif kind == "call":
            yield "type", a[0], b[0]
            yield "type", a[3], b[3]
            for t, u in zip(a[2], b[2]):
                yield "type", t, u
            yield "call", a, b


def resolve_classes(programs, wanted, bodies):
    names, evidence, alternatives = {}, {}, defaultdict(set)
    colors = [{}, {}]
    rounds = []
    for _ in range(3):
        colors = color_round(programs, colors)
        rounds.append([by_value(c) for c in colors])
    for depth in (2, 1, 0):
        left, right = rounds[depth]
        for label, owners in left.items():
            desired = wanted.intersection(owners) - names.keys()
            if not desired:
                continue
            targets = right.get(label, [])
            for owner in desired:
                alternatives[owner].update(targets)
            if len(owners) == len(targets) == 1 and depth:
                owner = owners[0]
                names[owner], evidence[owner] = targets[0], f"unique declaration graph at depth {depth}"
                continue
            if not targets or len(targets) > 64 or len(owners) > 64:
                continue
            # An exact class shape can recur (especially for generated models).
            # Only a body distinctive among peers on both sides can separate it.
            indexes = []
            for members, prog, body in zip((owners, targets), programs, bodies):
                index = defaultdict(set)
                for item in members:
                    for sig in body.substantial(prog[item]):
                        index[sig].add(item)
                indexes.append(index)
            pairs = [(next(iter(olds)), next(iter(news)))
                     for sig, olds in indexes[0].items() if len(olds) == 1
                     for news in [indexes[1].get(sig, ())] if len(news) == 1]
            for owner, target in unique_pairs(pairs).items():
                if owner in desired:
                    names[owner], evidence[owner] = target, "declarations and distinctive normalized method body"
    return names, evidence, alternatives


def semantic_atoms(method, body, known_types, fields, calls):
    """Name-independent anchors with target identities for already paired host symbols."""
    atoms = set()
    for opcode, kind, value in method.instructions():
        if kind == "field" and value in fields:
            atoms.add(("field", opcode, fields[value]))
        if kind == "call" and value in calls:
            atoms.add(("call", opcode, calls[value]))
        if kind == "call" and "/" in value[0]:
            atoms.add(("api", opcode, coarse_ref(kind, value, method.owner, {})))
        if kind == "type" and opcode == 0x22 and value in known_types:
            atoms.add(("new", known_types[value]))
        if kind == "const" and value in body.resources:
            atoms.add(("res", body.resources[value]))
        if kind == "string" and len(value) >= 5 and value != java(method.owner):
            atoms.add(("str", value))
    return atoms


def method_by_anchors(obj, candidates, peers, bodies, names, fields, calls):
    reverse = {v: v for v in names.values()}
    target_fields = {v: v for v in fields.values()}
    target_calls = {v: v for v in calls.values()}
    src = semantic_atoms(obj, bodies[0], names, fields, calls)
    for peer in peers:
        if peer != obj and shape(obj, category) == shape(peer, category):
            src.difference_update(semantic_atoms(peer, bodies[0], names, fields, calls))
    sets = [semantic_atoms(m, bodies[1], reverse, target_fields, target_calls) for m in candidates]
    votes = []
    for i, candidate in enumerate(candidates):
        unique = src & sets[i]
        for j, other in enumerate(sets):
            if i != j:
                unique = unique - other
        if unique:
            votes.append((candidate, unique))
    if len(votes) == 1 and len(votes[0][1]) >= 2:
        return votes[0][0]
    return None


def hierarchy(program, cls):
    pending = [cls]
    seen = set()
    while pending:
        owner = pending.pop()
        if owner in seen or owner not in program:
            continue
        seen.add(owner)
        cls = program[owner]
        yield cls
        pending.extend(cls.interfaces)
        pending.append(cls.superclass)


def contract_declarations(base, wanted, contract):
    # Return types are absent from reflection lookup keys but distinguish
    # overloaded getters, particularly in obfuscated host interfaces.
    referenced = set(wanted)
    method_keys = set(contract["methods"])
    field_keys = set(contract["fields"])
    required_fields, required_methods = set(), set()
    for owner in wanted & base.keys():
        for cls in hierarchy(base, owner):
            for method in cls.methods:
                if method_key(method, java(owner)) in method_keys:
                    required_methods.add((method.owner, method.name, method.params, method.returns))
                    referenced.add(method.returns)
                    referenced.update(method.params)
            for field in cls.fields:
                if java(owner) + "#" + field.name in field_keys:
                    required_fields.add((field.owner, field.name, field.type))
                    referenced.add(field.type)
    return referenced & base.keys(), required_fields, required_methods


def align_consumers(programs, bodies, wanted_types, required_fields):
    base, target = programs
    names, proof, alternatives = resolve_classes(programs, wanted_types, bodies)
    anchors = discover(programs, wanted_types - names.keys(), bodies)
    proof.update({owner: "globally distinctive code or resource anchors" for owner in anchors})
    names = unique_pairs(list(names.items()) + list(anchors.items()))
    known_methods, known_fields, calls = {}, set(), set()
    done = set()
    declared_types = set()
    type_edges = set()
    # Anchored consumers often identify tiny request/response classes whose
    # declarations alone are shared by dozens of generated message types.
    while fresh := names.keys() - done:
        if ("Lalwk;" in wanted_types and "Lalwk;" not in names and "Lawnc;" in names and "Lcqwn;" in names
                and {"Lawnc;", "Lcqwn;"} & fresh):
            layer = result_layer(target, names["Lawnc;"], names["Lcqwn;"])
            if layer and layer not in names.values():
                names["Lalwk;"] = layer
                proof["Lalwk;"] = "unique layer storing the paired renderer, limit and a fresh row list"
        for owner in fresh:
            dst = names[owner]
            parent, new_parent = base[owner].superclass, target[dst].superclass
            if parent in wanted_types and new_parent in target:
                declared_types.add((parent, new_parent))
            for interface in base[owner].interfaces:
                if interface in wanted_types:
                    matches = alternatives[interface].intersection(target[dst].interfaces)
                    if len(matches) == 1:
                        declared_types.add((interface, next(iter(matches))))
            # A unique typed declaration in a paired owner can also identify
            # a changed generated class carried in one slot of a long signature.
            indexes = [by_value({m: shape(m, category) for m in cls.methods})
                       for cls in (base[owner], target[dst])]
            for key, vals in indexes[0].items():
                others = indexes[1].get(key, ())
                if len(vals) != 1 or len(others) != 1:
                    continue
                m1, m2 = vals[0], others[0]
                params = list(zip(m1.params, m2.params))
                confirmed = {a for a, b in params if a in names and names[a] == b}
                if len(confirmed) >= 2 and all(names.get(a, b) == b for a, b in params):
                    type_edges.update((a, b) for a, b in params if a in wanted_types and b in target)
                    if m1.returns in wanted_types and m2.returns in target:
                        type_edges.add((m1.returns, m2.returns))
            for m1, m2 in pair_methods(base[owner], target[dst], bodies):
                known_methods[m1] = m2
                for kind, a, b in edges(m1, m2):
                    if kind == "type" and a in wanted_types and b in target:
                        type_edges.add((a, b))
                    elif kind == "field":
                        known_fields.add((a, b))
                    elif kind == "call":
                        calls.add((a, b))
        done.update(fresh)
        for a, b in unique_pairs(known_fields).items():
            if a in required_fields and names.get(a[0]) == b[0] and a[2] in wanted_types and b[2] in target:
                declared_types.add((a[2], b[2]))
        for a, b in unique_pairs(declared_types | set(names.items())).items():
            if a not in names and base[a].access == target[b].access:
                names[a], proof[a] = b, "declared parent or field type in a paired consumer"
        for owner, dst in unique_pairs(type_edges | set(names.items())).items():
            if owner not in names and owner in base and base[owner].access == target[dst].access:
                names[owner], proof[owner] = dst, "typed operand in a paired consumer"
    return names, proof, alternatives, known_methods, known_fields, calls


def utility_bindings(programs, bodies, names, proof, required_methods):
    # R8 may split one utility owner across many. Each of these two owners is
    # used for exactly one method in this Maps contract. Bind that role to its
    # consumer even when the rest of the old utility class moved elsewhere.
    utilities = locate_utilities(programs, bodies, names)
    accepted = {}
    for a, b in utilities.items():
        if a in required_methods and {m for m in required_methods if m[0] == a[0]} == {a}:
            if names.get(a[0], b[0]) != b[0] or any(v == b[0] and k != a[0] for k, v in names.items()):
                continue
            names[a[0]], proof[a[0]] = b[0], "unique Maps utility consumer"
            accepted[a] = b
    return accepted


def suggestion_callback(program, names):
    """Intersect the published sink with the handle's sink and verify the response signature."""
    required = ("Laymw;", "Layqc;", "Laync;", "Lcrbx;")
    if any(names.get(owner) not in program for owner in required):
        return None
    manager, handle, model, response = (names[owner] for owner in required)
    active = {f.type for f in program[manager].fields if not f.access & (0x8 | 0x10)}
    retained = {f.type for f in program[handle].fields if f.access & 0x10 and not f.access & 0x8}
    params = (response, "Lio/grpc/Status$Code;", "Z", "Ljava/util/List;")
    matches = []
    for owner in (active & retained) & program.keys():
        sink = program[owner]
        backrefs = [f.type for f in sink.fields if f.access & 0x10 and not f.access & 0x8]
        if backrefs.count(manager) != 1 or backrefs.count(model) != 1:
            continue
        if sum(m.params == params and m.returns == "V" and not m.access & 0x8 for m in sink.methods) == 1:
            matches.append(owner)
    return matches[0] if len(matches) == 1 else None


def suggestion_transports(program, names):
    """Recover a changed transport from both sides of the typed request and reply."""
    required = ("Laxma;", "Laxkb;", "Laync;", "Lcnrh;", "Lcrbx;", "Laymw;")
    if any(names.get(owner) not in program for owner in required):
        return
    interface, network, model, proto, response, _ = (names[key] for key in required)

    def final_types(cls):
        return {f.type for f in cls.fields if f.access & 0x18 == 0x10}

    # Two distinct request models share a manager. Only one retains the exact
    # generated message sent by this online handle.
    messages = [(cls.name, ty) for cls in program.values() if cls.superclass == model
                for ty in final_types(cls) if ty in program and program[ty].superclass == proto]
    for handle in program.values():
        if interface not in handle.interfaces or network not in final_types(handle):
            continue
        sink = suggestion_callback(program, {**names, "Layqc;": handle.name})
        if not sink:
            continue
        params = (response, "Lio/grpc/Status$Code;", "Z", "Ljava/util/List;")
        # The response page is read in both the handle and its manager callback.
        reads = [{ref for m in methods for op, kind, ref in m.instructions()
                  if kind == "field" and op == 0x54 and ref[0] == response}
                 for methods in (handle.methods, [m for m in program[sink].methods if m.params == params])]
        for query, packet in messages:
            if packet not in final_types(handle):
                continue
            for _, _, page in reads[0] & reads[1]:
                if page not in program or program[page].superclass != proto:
                    continue
                mapping = {"Laymv;": sink, "Layqc;": handle.name, "Laymt;": query,
                           "Lcrbz;": packet, "Lcrbv;": page}
                if all(names.get(k, v) == v for k, v in mapping.items()):
                    yield mapping


def detail_callback_fields(program, names):
    """The merged callback has three Object slots. Identify decoder and receiver by consumption."""
    required = ("Lbvzz;", "Latlq;", "Lcftt;", "Looi;")
    if any(names.get(key) not in program for key in required):
        return {}
    owner, decoder, response, place = [names[key] for key in required]
    code = "Lio/grpc/Status$Code;"
    callbacks = [m for m in program[owner].methods if m.params == (response, code, "Z") and m.returns == "V"]
    if len(callbacks) != 1:
        return {}
    reads = list(callbacks[0].instruction_offsets())
    units = callbacks[0].code_units()[2]
    decoders, successes, errors = set(), set(), set()
    for i, (pc, op, _, ref) in enumerate(reads[:-1]):
        if op != 0x54 or ref[0] != owner or ref[2] != "Ljava/lang/Object;":
            continue
        dest = (units[pc] >> 8) & 15
        at, opcode, _, value = reads[i + 1]
        if opcode == 0x1f and value == decoder and units[at] >> 8 == dest:
            decoders.add(ref)
        if opcode == 0x72 and units[at + 2] & 15 == dest and value[3] == "V":
            if value[2] == (place,):
                successes.add(ref)
            elif value[2] == (place, code):
                errors.add(ref)
    if len(decoders) != 1 or len(successes) != 1 or successes != errors or decoders & successes:
        return {}
    return {("Lbvzz;", "b", "Ljava/lang/Object;"): next(iter(successes)),
            ("Lbvzz;", "c", "Ljava/lang/Object;"): next(iter(decoders))}


def layer_directory(program, activity):
    """Pair the mutable activity registry with its final controller table."""
    ctor = ("Ljava/util/concurrent/Executor;", "Ljava/util/Map;", "Ljava/util/Set;")
    matches = [f.type for f in program[activity].fields if not f.access & 0x18 and f.type in program
               and any(m.name == "<init>" and m.params == ctor for m in program[f.type].methods)
               and sum(d.type == "Ljava/util/concurrent/ConcurrentMap;" and d.access & 0x18 == 0x10
                       for d in program[f.type].fields) == 1]
    return matches[0] if len(matches) == 1 else None


def compact_suggestion(program, names):
    """Require the same request, packet and page at the manager, sender and callback."""
    required = ("Laymw;", "Layqc;", "Laymv;", "Laypz;", "Lcrbz;", "Lcrbx;", "Lcrbv;")
    if not all(names.get(key) in program for key in required):
        return None
    manager, handle, sink, mode, packet, response, page = (names[key] for key in required)

    def slot(owner, ty, final=True):
        return sum(f.type == ty and f.access & 0x18 == (0x10 if final else 0)
                   for f in program[owner].fields) == 1

    if not (slot(handle, packet) and slot(handle, sink) and slot(manager, sink, False)
            and slot(sink, manager)):
        return None
    models = [f.type for f in program[sink].fields if f.access & 0x18 == 0x10 and f.type in program
              and slot(manager, f.type, False) and slot(f.type, mode) and slot(f.type, packet)]
    if len(models) != 1:
        return None
    model = models[0]
    callbacks = [m for m in program[sink].methods if not m.access & 0x8 and m.returns == "V"
                 and m.params == (response, "Lio/grpc/Status$Code;", "Z")]
    if len(callbacks) != 1:
        return None
    callback = callbacks[0]
    calls = {ref for _, kind, ref in callback.instructions() if kind == "call" and ref[0] == model}
    getters = [ref for ref in calls if ref[2:] == ((), "Ljava/lang/String;")]
    if len(getters) != 1 or not any(ref[2:] == ((response, "Z"), "V") for ref in calls):
        return None
    sender_calls = {ref for m in program[handle].methods for _, kind, ref in m.instructions()
                    if kind == "call"}
    if (sink, callback.name, callback.params, "V") not in sender_calls:
        return None
    reads = [{ref for m in group for op, kind, ref in m.instructions()
              if op == 0x54 and kind == "field" and ref[0] == response and ref[2] == page}
             for group in (program[handle].methods, [callback])]
    if len(reads[0] & reads[1]) == 1:
        return model, callback.name, getters[0][1]
    return None


def revised_bindings(target, names, proof, contract):
    """Resolve only the verified alternate shapes. Never pick one of several overloads."""
    methods = {}
    if "ajjd" in contract["classes"] and "Lajjd;" not in names and "Lmyb;" in names:
        directory = layer_directory(target, names["Lmyb;"])
        if directory and directory not in names.values():
            names["Lajjd;"] = directory
            proof["Lajjd;"] = "activity registry with a single final controller map"
    if SUGGEST in contract["methods"] and "Laymt;" not in names:
        shape = compact_suggestion(target, names)
        if shape:
            model, reply, query = shape
            if (names.get("Laync;", model) == model and
                    not any(v == model and k != "Laync;" for k, v in names.items())):
                names["Laync;"] = model
                proof["Laync;"] = "current model holds the sender packet and the source enum"
                methods[SUGGEST_COMPACT] = reply
                methods["aync#h()"] = query
    if RECENT in contract["methods"] and all(k in names for k in ("Layqz;", "Lcjwe;", "Lcjbm;", "Lbkas;")):
        params = ("Ljava/lang/String;", "Ljava/lang/String;", names["Lcjwe;"], names["Lcjbm;"])
        entries = [m for m in target[names["Layqz;"]].methods if m.returns == "V" and not m.access & 8
                   and m.params in (params, params + (names["Lbkas;"],))]
        if len(entries) == 1 and len(entries[0].params) == 5:
            methods[RECENT_POINT] = entries[0].name
    return methods


def locate(programs, contract, bodies):
    base, target = programs
    wanted = {descriptor(k) for k in contract["classes"]}
    wanted_types, required_fields, required_methods = contract_declarations(base, wanted, contract)
    names, proof, alternatives, known_methods, known_fields, calls = align_consumers(
        programs, bodies, wanted_types, required_fields)
    if "Laymv;" in wanted:
        bindings = list(suggestion_transports(target, names))
        if len(bindings) == 1:
            for owner, target_name in bindings[0].items():
                if owner not in names and target_name not in names.values():
                    names[owner] = target_name
                    proof[owner] = "paired suggestion payload, manager callback and response page"
    revised = revised_bindings(target, names, proof, contract)
    contract = target_contract(contract, revised)
    wanted = {descriptor(k) for k in contract["classes"]}
    accepted = utility_bindings(programs, bodies, names, proof, required_methods)
    classes = {java(k): java(v) for k, v in names.items() if k in wanted}
    result = {"classes": classes, "methods": {}, "fields": {}, "unresolved": {},
              "evidence": {"classes": {java(k): v for k, v in proof.items() if k in wanted and k in names}, "methods": {}, "fields": {}}}
    for k in sorted(wanted - names.keys()):
        opts = sorted(map(java, alternatives[k]))
        result["unresolved"]["class " + java(k)] = {"count": len(opts), "candidates": opts[:12]}

    # This merged Maps helper uses the same three Object fields for several
    # unrelated constructors. The result layer constructor determines their roles.
    layer_fields = {f for f in required_fields if f[0] == "Lalwk;"}
    known_fields = {(a, b) for a, b in known_fields if a not in layer_fields}
    other_fields, other_calls = suggest(programs, bodies, names,
                                        required_fields - unique_pairs(known_fields).keys(),
                                        required_methods - unique_pairs(calls).keys())
    field_refs = unique_pairs(known_fields | set(other_fields.items()))
    field_refs.update(detail_callback_fields(target, names))
    call_refs = unique_pairs(calls | set(other_calls.items()) | set(accepted.items()))

    def compatible(ty, other):
        if ty.startswith("[") and other.startswith("["):
            return compatible(ty[1:], other[1:])
        return names.get(ty) == other if ty in names else category(ty) == category(other)

    for kind in ("methods", "fields"):
        for key in sorted(contract[kind]):
            if kind == "methods" and key in revised:
                result[kind][key] = revised[key]
                result["evidence"][kind][key] = ("unique typed history dispatch with optional point"
                    if key == RECENT_POINT else "sender, callback and current suggestion model agree")
                continue
            ref_owner = key.split("#")[0]
            owner = descriptor(ref_owner)
            members = []
            candidates = []
            reason = ""
            if owner in names:
                for cls in hierarchy(base, owner):
                    if kind == "methods":
                        members = [m for m in cls.methods if method_key(m, ref_owner) == key]
                        members = [m for m in members if not m.access & 0x40] or members
                    else:
                        members = [f for f in cls.fields if ref_owner + "#" + f.name == key]
                    if members:
                        break
            if len(members) == 1 and members[0].owner in names:
                obj = members[0]
                dst = target[names[obj.owner]]
                # An inherited member must still be reachable from the lookup receiver.
                if not any(cls.name == dst.name for cls in hierarchy(target, names[owner])):
                    result["unresolved"][kind + " " + key] = {"reason": "target declaring class outside hierarchy"}
                    continue
                if kind == "methods":
                    candidates = [m for m in dst.methods
                                  if shape(m, category) == shape(obj, category)
                                  and compatible(obj.returns, m.returns)
                                  and all(compatible(x, y) for x, y in zip(obj.params, m.params))]
                    if key == "asya#c()" and not candidates:
                        # The detach method became package-private. Require the same
                        # complete body, including the synchronized Map.remove call.
                        candidates = [m for m in dst.methods if m.access == (obj.access & ~1)
                                      and not m.params and m.returns == "V" and m.code_offset
                                      and bodies[0].signature(obj) == bodies[1].signature(m)]
                        reason = "identical subscriber removal body with package visibility"
                    if key == "ayqc#c()":
                        policy = (names.get("Laxkb;"), result[kind].get("axkb#q()"), (), "Z")
                        candidates = [m for m in candidates if any(
                            role == "call" and ref == policy for _, role, ref in m.instructions())]
                        reason = "suggestion transport entry checks the online policy"
                    if key == "awmp#h()":
                        # d() is resolved first. Require the same proto getter in
                        # the candidate's non-text flags and all four guard clauses.
                        proto = (dst.name, result[kind].get("awmp#d()"), (), names.get("Lcrbo;"))
                        predicate = request_predicate(dst, target, proto)
                        candidates = [m for m in candidates if m == predicate]
                    ref = call_refs.get((obj.owner, obj.name, obj.params, obj.returns))
                    if obj in known_methods:
                        candidates = [m for m in candidates if known_methods[obj] == m]
                        reason = "paired method body and parameter types"
                    if ref:
                        candidates = [m for m in candidates if (m.owner, m.name, m.params, m.returns) == ref]
                        reason = "aligned call site and parameter types"
                    if len(candidates) > 1 and obj.code_offset:
                        by_body = [m for m in candidates
                                   if bodies[0].signature(obj) == bodies[1].signature(m)]
                        survivors = []
                        for candidate in by_body:
                            compatible_refs = all(
                                (a not in field_refs or field_refs[a] == b) if role == "field"
                                else (a not in call_refs or call_refs[a] == b) if role == "call"
                                else compatible(a, b)
                                for role, a, b in edges(obj, candidate)
                            )
                            if compatible_refs:
                                survivors.append(candidate)
                        if survivors:
                            candidates, reason = survivors, "method body with aligned consumer operands"
                    if len(candidates) > 1:
                        best = method_by_anchors(obj, candidates, base[obj.owner].methods, bodies, names,
                                                 field_refs, call_refs)
                        if best:
                            candidates, reason = [best], "distinctive calls, field accesses or resource anchors"
                else:
                    candidates = [f for f in dst.fields if f.access == obj.access and compatible(obj.type, f.type)]
                    ref = field_refs.get((obj.owner, obj.name, obj.type))
                    if ref:
                        candidates = [f for f in candidates if (f.owner, f.name, f.type) == ref]
                        reason = "aligned field access in paired consumer"
            if len(candidates) == 1:
                result[kind][key] = candidates[0].name
                result["evidence"][kind][key] = reason or "unique typed declaration in paired owner"
            else:
                result["unresolved"][kind + " " + key] = {"count": len(candidates),
                    "candidates": sorted({obj.name for obj in candidates})[:12]}
    return result


def identify(paths):
    apks = []
    for path in paths:
        digest = sha256()
        with path.open("rb") as src:
            for chunk in iter(lambda: src.read(1024 * 1024), b""):
                digest.update(chunk)
        apks.append({"name": path.name, "sha256": digest.hexdigest()})
    return {"apks": apks}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--baseline", type=Path, nargs="+", required=True)
    parser.add_argument("--target", type=Path, nargs="+", required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    contract = json.loads(Path(__file__).with_name("contract.json").read_text())
    sets = [apk_paths(group) for group in (args.baseline, args.target)]
    identities = list(map(identify, sets))
    cache = {}
    programs, bodies = [], []
    for paths, identity in zip(sets, identities):
        key = tuple(sorted(a["sha256"] for a in identity["apks"]))
        if key not in cache:
            cache[key] = ({c.name: c for c in iter_classes(paths)}, Bodies(resource_names(paths)))
        program, body = cache[key]
        programs.append(program)
        bodies.append(body)
    result = locate(programs, contract, bodies)
    result.update(schema=1, baseline=identities[0], target=identities[1])
    if identities != list(map(identify, sets)):
        raise ValueError("APK set changed during discovery")
    with tempfile.NamedTemporaryFile("w", dir=args.output.parent, delete=False) as out:
        json.dump(result, out, indent=2, ensure_ascii=True, sort_keys=True)
        out.write("\n")
    Path(out.name).replace(args.output)
    print(f"Located {len(result['classes'])} classes, {len(result['methods'])} methods, "
          f"{len(result['fields'])} fields; {len(result['unresolved'])} unresolved.", file=sys.stderr)


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, zipfile.BadZipFile) as error:
        sys.exit(str(error))
