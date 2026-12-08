"""Match changed Maps class declarations using distinctive code and resource anchors."""
from collections import defaultdict
from functools import lru_cache
import struct


@lru_cache(maxsize=65536)
def _type(desc):
    if desc.startswith("["):
        return "[" + _type(desc[1:])
    return "L?" if desc.startswith("L") and "/" not in desc else desc


def _site(method):
    special = method.name if method.name in ("<init>", "<clinit>") else ""
    return method.access, special, tuple(map(_type, method.params)), _type(method.returns)


def _width(method):
    return struct.unpack_from("<I", method.dex.data, method.code_offset + 12)[0]


def _literals(method, resources):
    for _, kind, value in method.instructions():
        if kind == "const" and value in resources:
            yield "resource", resources[value]
        elif kind == "string" and 7 <= len(value) <= 4096:
            yield "string", value


def _method_keys(method, body, site, include_digest, literals):
    resources = body.resources
    if include_digest:
        count, digest = body.signature(method)
        if count >= 12:
            yield site, ("body", digest)
    if literals:
        for literal in _literals(method, resources):
            yield site, literal


def _index(program, body, sites, widths, wanted):
    # A desired anchor may occur in many unrelated classes. Only a unique
    # occurrence among *all* compatible methods on each side is admissible.
    index = {}
    for cls in program.values():
        for method in cls.methods:
            if not method.code_offset:
                continue
            site = _site(method)
            if site not in sites:
                continue
            width_match = (site, _width(method)) in widths
            for key in _method_keys(method, body, site, width_match, sites[site]):
                if key not in wanted:
                    continue
                entry = index.get(key)
                if entry is None:
                    index[key] = cls.name
                elif entry != cls.name:
                    index[key] = False
    return index


def discover(programs, missing, bodies):
    """Return candidates supported by at least two globally distinctive anchors.

    An anchor must resolve to one owner on both sides. An owner split, merge
    or contradictory candidate is excluded. A literal and the body containing
    that same literal count as a single observation.
    """
    baseline, target = programs
    if not missing:
        return {}
    wanted = defaultdict(set)
    sites = {}
    widths = set()
    for owner in missing:
        if owner not in baseline:
            continue
        for method in baseline[owner].methods:
            if not method.code_offset:
                continue
            site = _site(method)
            keys = set(_method_keys(method, bodies[0], site, True, True))
            for key in keys:
                wanted[key].add(method)
            if keys:
                sites[site] = sites.get(site, False) or any(k[1][0] != "body" for k in keys)
                if any(k[1][0] == "body" for k in keys):
                    widths.add((site, _width(method)))
    if not wanted:
        return {}
    left = _index(baseline, bodies[0], sites, widths, wanted)
    right = left if baseline is target else _index(target, bodies[1], sites, widths, wanted)
    votes = defaultdict(lambda: defaultdict(set))
    for key, methods in wanted.items():
        a, b = left.get(key), right.get(key)
        if a and b:
            votes[a][b].update((key[1], method) for method in methods)
    consensus = {}
    reverse = defaultdict(set)
    for a, targets in votes.items():
        for b in targets:
            reverse[b].add(a)
        if len(targets) != 1:
            continue
        b, evidence = next(iter(targets.items()))
        if baseline[a].access != target[b].access or _type(baseline[a].superclass) != _type(target[b].superclass):
            continue
        literals = {anchor for anchor, _ in evidence if anchor[0] != "body"}
        body_digests = {anchor for anchor, _ in evidence if anchor[0] == "body"}
        methods = {method for _, method in evidence}
        if len(literals) >= 2 or len(body_digests) >= 2 or (literals and body_digests and len(methods) >= 2):
            consensus[a] = b
    return {a: b for a, b in consensus.items() if len(reverse[b]) == 1}
