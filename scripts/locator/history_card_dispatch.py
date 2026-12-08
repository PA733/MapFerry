#!/usr/bin/env python3
"""Verify the shared ordinary place-card entry and its comparison of an already open card."""
import argparse
import json
from pathlib import Path

if __package__:
    from .dex import apk_paths
    from .history_reader import read_history
    from .locate import identify
    from .place_identity import equal_halves
    from .relations import Index, MissingEvidence, descriptor, insns, overwrites, refs, sig, unique
else:
    from dex import apk_paths
    from history_reader import read_history
    from locate import identify
    from place_identity import equal_halves
    from relations import Index, MissingEvidence, descriptor, insns, overwrites, refs, sig, unique


def incoming_models(ix, method, model, setter):
    """Match the snapshot constructor, its holder read and the model register after the cast."""
    body = list(insns(method))
    for i, construct in enumerate(body[:-5]):
        if construct[2] != 'call' or construct[3][1:3] != ('<init>', (setter.owner,)):
            continue
        read, use, result, cast = body[i + 1:i + 5]
        if not (read[1] == 0x54 and read[4][1] == construct[4][0]
                and use[2] == 'call' and use[3][2:] == ((read[3][2],), 'Ljava/io/Serializable;')
                and use[4] == read[4][:1] and result[1] == 0x0c):
            continue
        reg = result[4][0]
        if cast[1] in (0x07, 0x08, 0x09) and cast[4][1] == reg:
            reg, cast = cast[4][0], body[i + 5]
        if cast[1:4] != (0x1f, 'type', model) or cast[4] != (reg,):
            continue
        ctor = ix.methods[construct[3]]
        this_register = ctor.code_units()[0] - 2
        copies = list(insns(ctor))
        holder = unique((get[3] for get, put in zip(copies, copies[1:])
                         if get[1] == 0x54 and get[3][0] == setter.owner
                         and get[4][1] == this_register + 1 and put[1] == 0x5b
                         and put[3] == read[3] and put[4] == (get[4][0], this_register)),
                        'same selected holder copied into snapshot')
        if not any(op == 0x5b and field == holder for op, _, field in setter.instructions()):
            raise MissingEvidence('history model setter does not write the selected holder')
        yield cast[0], reg, holder


def detail_paths(ix):
    """Trace the normal details starter and the fetcher's separate, direct gRPC path."""
    fetch = unique(ix.anchor('string', 'PlaceDetailsFetcherImpl.fetchDetails.fetchPlacemark'), 'place fetch')
    pairs = set()
    for factory in refs(fetch, 'call'):
        if factory[0] != fetch.owner or factory not in ix.methods:
            continue
        for start in refs(ix.methods[factory], 'call'):
            if start[0] != factory[3] or start[2:] != ((), 'V') or start not in ix.methods:
                continue
            legs = refs(ix.methods[start], 'call')
            for alternate in ix.classes[fetch.owner].methods:
                shared = legs & refs(alternate, 'call')
                for online in shared:
                    if online[0] != alternate.returns or online[2:] != ((), 'V') or online not in ix.methods:
                        continue
                    if not any(f[2] == 'Lio/grpc/Status$Code;' for f in refs(ix.methods[online], 'field')):
                        continue
                    if any(build[3] == online[0] for build in shared):
                        pairs.add((start, sig(alternate), online))
    normal, direct, online = unique(pairs, 'dual and direct fetch paths share a typed transport starter')
    return {'fetch': descriptor(sig(fetch)), 'normalStart': descriptor(normal),
            'directFetch': descriptor(direct), 'sharedOnlineStart': descriptor(online)}


def compares_only_low(method, low):
    rows = list(insns(method))
    if [r[1] for r in rows] != [0x38, 0x53, 0x53, 0x31, 0x39, 0x12, 0x28, 0x12, 0x0f]:
        return False
    registers, _, units = method.code_units()
    null, left, right, cmp, mismatch, yes, skip, no, finish = rows
    operands = units[cmp[0] + 1]
    return (descriptor(left[3]) == descriptor(right[3]) == low
            and left[4] == (operands & 255, registers - 2)
            and right[4] == (operands >> 8, registers - 1)
            and null[4] == (registers - 1,) and cmp[4] == mismatch[4]
            and null[0] + units[null[0] + 1] == mismatch[0] + units[mismatch[0] + 1] == no[0]
            and skip[0] + (units[skip[0]] >> 8) == finish[0]
            and yes[3] == 1 and no[3] == 0 and yes[4] == no[4] == finish[4])


def check(paths):
    ix = Index(paths)
    history = read_history(ix)

    def mapped(key):
        symbol = history[key]
        return unique((m for m in ix.classes[symbol.split('->')[0]].methods if descriptor(sig(m)) == symbol), key)

    def anchored(label):
        return unique(ix.anchor('string', label), label)

    route, wrapper, setter = (mapped(k) for k in ('placeDispatch', 'showPlaceCard', 'setCardPlace'))
    common = anchored('PlacePageVeneerImpl.openPlacePageInternal')
    click = anchored('SearchVeneerImpl.handleSearchResultClick')
    display = anchored('SearchVeneerImpl.displaySearchResult')
    for caller, callee in ((click, wrapper), (route, wrapper), (wrapper, common), (display, common)):
        if sig(callee) not in refs(caller, 'call'):
            raise MissingEvidence(f'no shared route from {descriptor(sig(caller))} to {descriptor(sig(callee))}')

    model, = setter.params
    body = list(insns(common))
    match = unique((r for r in body if r[2] == 'call' and r[3][0] == model
                    and r[3][2:] == ((model,), 'Z')), 'current-card comparison')
    source, _, holder = unique(((pc, reg, field) for pc, reg, field in incoming_models(ix, common, model, setter)
                                if pc < match[0] and reg == match[4][1] and not any(
                                    overwrites(r, reg) for r in body if pc < r[0] < match[0])),
                               'selected model reaches the comparison')
    # The other operand is read from the controller's current sheet holder.
    # Both its nullable getter and the compare must use these same registers.
    current = set()
    for call, result, read, value, cast in zip(body, body[1:], body[2:], body[3:], body[4:]):
        if not (call[2] == 'call' and call[3][0] == common.owner and call[3][2:] == ((), holder[2])
                and result[1] == 0x0c and read[2] == 'call' and read[4] == result[4]
                and read[3][2:] == ((holder[2],), 'Ljava/io/Serializable;')
                and value[1] == 0x0c and cast[1:4] == (0x1f, 'type', model)
                and value[4] == cast[4] == match[4][:1] and cast[0] < match[0]
                and not any(overwrites(r, cast[4][0]) for r in body if cast[0] < r[0] < match[0])):
            continue
        getter = ix.methods[call[3]]
        for get_sheet in refs(getter, 'call'):
            current.update(f for f in refs(getter, 'field') if get_sheet[0] == common.owner
                           and get_sheet[2] == () and f[0] == get_sheet[3] and f[2] == holder[2])
    sheet_holder = unique(current, 'current sheet holder used as other comparison operand')
    low = history['dedupeFeatureHalf']
    id_type = low.split('->')[0]
    feature = unique((m for m in ix.classes[model].methods if m.params == () and m.returns == id_type),
                     'place feature ID accessor')
    equals = ix.methods[id_type, 'equals', ('Ljava/lang/Object;',), 'Z']
    halves = equal_halves(equals, id_type)
    if not halves or low not in {descriptor(f) for f in halves}:
        raise MissingEvidence('both halves of the native ID equality')
    comparisons = set()
    for identifier in refs(ix.methods[match[3]], 'call'):
        if identifier not in ix.methods or identifier[2:] != ((identifier[0],), 'Z'):
            continue
        for pair in refs(ix.methods[identifier], 'call'):
            if pair not in ix.methods or pair[0] != id_type or pair[2:] != ((id_type,), 'Z'):
                continue
            if compares_only_low(ix.methods[pair], low):
                comparisons.add((identifier, pair))
    identifier, pair = unique(comparisons, 'existing-card identifier path compares the low half')
    return {'schema': 1, 'apks': identify(paths)['apks'],
            'searchResultClick': descriptor(sig(click)), 'recentPlaceClick': descriptor(sig(route)),
            'via': descriptor(sig(wrapper)), 'searchDisplayDirect': descriptor(sig(display)),
            'commonCardEntry': descriptor(sig(common)), 'selectedHolder': descriptor(holder),
            'currentSheetHolder': descriptor(sheet_holder),
            'selectedModelCastPC': source, 'currentCardComparisonPC': match[0],
            'modelFeature': descriptor(sig(feature)), 'exactFeatureEquality': descriptor(sig(equals)),
            'exactFeatureHalves': sorted(descriptor(f) for f in halves),
            'sameCardFeatureBranch': [descriptor(ref) for ref in (match[3], identifier, pair)],
            'sameCardFeatureHalf': low, 'detailTransport': detail_paths(ix)}


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('apks', nargs='+', type=Path)
    print(json.dumps(check(apk_paths(parser.parse_args().apks)), indent=2))
