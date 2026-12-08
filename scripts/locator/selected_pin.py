"""Locate the selected placemark display coordinate independently of the search-result layer."""
import argparse
import json
from pathlib import Path


def selected_pin(index):
    if __package__:
        from .relations import MissingEvidence, insns, sig, unique
    else:
        from relations import MissingEvidence, insns, sig, unique

    entry = unique(index.anchor('string', 'PlacesheetFragment.activatePlacemark'), 'selected placemark activation')
    body = list(insns(entry))
    if entry.params != ('Z',) or entry.returns != 'V':
        raise MissingEvidence('Unexpected activation signature')
    this = entry.code_units()[0] - entry.code_units()[1]
    # Active fragment -> current place -> canonical point -> initially empty display-point cache.
    def starts():
        for i in range(len(body) - 5):
            active, gate, get, place, position, point = body[i:i + 6]
            if (active[1] == 0x55 and active[4][1] == this and gate[1] == 0x38
                    and gate[4] == active[4][:1] and get[2] == 'call' and get[4] == (this,)
                    and place[1] == 0x0c and position[2] == 'call' and position[4] == place[4]
                    and position[3][0] == get[3][3] and point[1] == 0x0c):
                yield active[3], get[3], position[3], point[4][0]

    active, get_place, position, point_reg = unique(starts(), 'active fragment and current place coordinate')
    caches = [(read[3], put[0]) for read, guard, put in zip(body, body[1:], body[2:])
              if read[1] == 0x54 and read[3][0] == entry.owner and read[3][2] == position[3]
              and read[4][1] == this and guard[1] == 0x39 and guard[4] == read[4][:1]
              and put[1] == 0x5b and put[3] == read[3] and put[4] == (point_reg, this)]
    cache, pc = unique(caches, 'cache filled from the canonical point only if absent')
    controller, layer, rendered = unique(((outer[3], child[3], read[4][0])
        for outer, guard, child, read in zip(body, body[1:], body[2:], body[3:])
        if outer[0] > pc and outer[1] == 0x54 and outer[3][0] == entry.owner and outer[4][1] == this
        and guard[1] == 0x38 and guard[4] == outer[4][:1] and child[1] == 0x54
        and child[3][0] == outer[3][2] and child[4][1] == outer[4][0]
        and read[1] == 0x54 and read[3] == cache), 'selected map layer and its display coordinate')
    draw = unique((r[3] for r in body if r[2] == 'call' and r[3][0] == layer[2]
                   and r[3][2:] == ((get_place[3], position[3], 'Z'), 'V') and r[4][2] == rendered),
                  'selected place and display point reach the same map layer')
    draw_body = list(insns(index.methods[draw]))
    engine, submit = unique(((read[3], call[3]) for read, call, end in zip(draw_body, draw_body[1:], draw_body[2:])
        if read[1] == 0x54 and read[3][0] == layer[2] and call[1] == 0x72 and call[3][0] == read[3][2]
        and len(call[3][2]) == 1 and call[4][0] == read[4][0] and end[1] == 0x0e),
        'selected marker submitted to the owning map engine')
    view_uses = set()
    parent = index.classes[entry.owner]
    while parent.superclass in index.classes:
        parent = index.classes[parent.superclass]
        for method in parent.methods:
            if method.returns != 'Z' or method.params:
                continue
            rows = list(insns(method))
            uses = {}
            for get, after, following in zip(rows, rows[1:], rows[2:]):
                if get[1] != 0x54 or get[3][2] != 'Landroid/view/View;':
                    continue
                use = following if after[1] == 0x38 and after[4] == get[4][:1] else after
                if use[2] == 'call' and use[3][0] == 'Landroid/view/View;' and use[4] == get[4][:1]:
                    uses.setdefault(get[3], set()).add(use[3][1])
            view_uses.update((field, sig(method)) for field, calls in uses.items()
                             if {'getWindowToken', 'getVisibility'} <= calls)
    view, visible = unique(view_uses, 'fragment root used for attachment and visibility')
    roles = {'selected_activate': sig(entry), 'selected_place': get_place, 'selected_cache': cache,
             'selected_controller': controller, 'selected_layer': layer, 'selected_map': engine,
             'selected_active': active, 'selected_view': view}
    return roles, [sig(entry), active, get_place, position, cache, controller, layer, draw, engine, submit, visible, view]


if __name__ == '__main__':
    from dex import apk_paths
    from locate import identify
    from relations import Index, descriptor

    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('apks', nargs='+', type=Path)
    paths = apk_paths(parser.parse_args().apks)
    roles, chain = selected_pin(Index(paths))
    print(json.dumps({'apks': identify(paths)['apks'], 'roles': {k: descriptor(v) for k, v in roles.items()},
                      'chain': [descriptor(s) for s in chain]}, indent=2))
