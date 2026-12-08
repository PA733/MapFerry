#!/usr/bin/env python3
"""Locate Maps' recent-place identity writer, cache file and reopen path in an APK set."""
import argparse
import json
from pathlib import Path

if __package__:
    from .dex import apk_paths
    from .history_reader import read_history
    from .locate import identify
    from .relations import Index, MissingEvidence, STRING, descriptor, insns, overwrites, refs, sig, unique
else:
    from dex import apk_paths
    from history_reader import read_history
    from locate import identify
    from relations import Index, MissingEvidence, STRING, descriptor, insns, overwrites, refs, sig, unique

LITE = 'Lcom/google/protobuf/MessageLite;'
CACHE = 'new_recent_history_cache_search'


def calls(method):
    return refs(method, 'call')


def history_feature_store(ix, method):
    # The model getter returns a pair of longs. Its string formatter consumes both
    # fields and delegates to the formatter containing the host's "0x...:0x..." form.
    body = list(insns(method))
    regs, incoming, _ = method.code_units()
    model = regs - incoming + 1
    found = []
    for i, (_, _, kind, getter, args) in enumerate(body[:-4]):
        if (kind != 'call' or getter[0] != method.params[0] or args != (model,)
                or getter[2] or getter[3] not in ix.classes):
            continue
        key = ix.classes[getter[3]]
        pair = [f for f in key.fields if not f.access & 8]
        if len(pair) != 2 or any(f.type != 'J' for f in pair):
            continue
        first, fmt, result = body[i + 1:i + 4]
        if (first[1] != 0x0c or fmt[2] != 'call' or fmt[3][0] != key.name or fmt[3][2:] != ((), STRING)
                or fmt[4] != first[4] or result[1] != 0x0c):
            continue
        formatter = ix.methods[fmt[3]]
        if {(f.owner, f.name, f.type) for f in pair} != refs(formatter, 'field'):
            continue
        if not any(c in ix.methods and c[2:] == (('J', 'J'), STRING)
                   and {'0x', ':0x'} <= refs(ix.methods[c], 'string') for c in calls(formatter)):
            continue
        for row in body[i + 4:]:
            if row[1] == 0x5b and row[4][0] == result[4][0] and row[3][2] == STRING:
                found.append((getter, fmt[3], row[3], row[0]))
                break
            if overwrites(row, result[4][0]):
                break
    return unique(found, 'stringified complete feature ID written to a place history record')


def variant(body, record, payload, tag):
    """Require a built typed payload and the matching oneof case on the same envelope."""
    for i, data in enumerate(body[:-1]):
        j = i + 1
        if body[j][2] == 'const':
            j += 1
        if j >= len(body):
            continue
        case = body[j]
        if (data[1] != 0x5b or data[3][0] != record or data[3][2] != 'Ljava/lang/Object;'
                or case[1] != 0x59 or case[3][0] != record or data[4][1] != case[4][1]):
            continue
        window = body[max(i - 8, 0):i]
        casts = [(at, r) for at, r in enumerate(window) if r[1] == 0x1f and r[4] == (data[4][0],)]
        last = next((r for r in reversed(body[:j]) if overwrites(r, case[4][0])), None)
        if not casts or not last or last[2:4] != ('const', tag):
            continue
        at, cast = casts[-1]
        if payload is not None and cast[3] != payload:
            continue
        if not any(overwrites(row, data[4][0]) for row in window[at + 1:]):
            return data[3], case[3]
    raise MissingEvidence(f'missing typed oneof case {tag}')


def write_history(ix):
    cache_ctor = unique(ix.anchor('string', CACHE), 'named search history cache constructor')
    owner = cache_ctor.owner
    writers = [m for m in ix.anchor('string', 'establishment_service')
               if m.params[1:] == ('I',) and m.returns == 'V' and any(c[0] == owner for c in calls(m))]
    writer = unique(writers, 'place history writer calling the named cache owner')
    getter, formatter, feature, feature_pc = history_feature_store(ix, writer)
    submit = unique((c for c in calls(writer) if c[0] == owner and len(c[2]) == 1 and c[3] == 'V'),
                    'submit built record')
    record, = submit[2]
    data, case = variant(list(insns(writer)), record, feature[0], 4)
    text = unique((m for m in ix.classes[writer.owner].methods if m.params == (STRING, STRING)
                   and submit in calls(m)), 'text history writer')
    if variant(list(insns(text)), record, None, 5) != (data, case):
        raise MissingEvidence('text and place history use different envelopes')

    # Follow the cache-specific field from the constructor and require the same
    # receiver field in the fan-in before the queue is updated.
    ctor = list(insns(cache_ctor))
    pos = next(i for i, r in enumerate(ctor) if r[2:4] == ('string', CACHE))
    open_call = ctor[pos + 1]
    if open_call[2] != 'call' or ctor[pos][4][0] not in open_call[4] or ctor[pos + 2][1] != 0x0c:
        raise MissingEvidence('named storage handle is missing')
    file_owner = open_call[3][3]
    storage_reg = ctor[pos + 2][4][0]
    cache_fields = []
    for i in range(pos + 3, len(ctor) - 2):
        factory, result, store = ctor[i:i + 3]
        if (factory[2] == 'call' and file_owner in factory[3][2] and storage_reg in factory[4]
                and result[1] == 0x0c and store[1] == 0x5b and store[4][0] == result[4][0]
                and store[3][0] == owner and store[3][2] == factory[3][3]):
            cache_fields.append(store[3])
        if overwrites(factory, storage_reg):
            break
    cache_field = unique(cache_fields, 'search cache field')
    queue_type = cache_field[2]
    gated = unique((ix.methods[c] for c in calls(ix.methods[submit]) if c[0] == owner
                    and c[2:] == ((record,), 'V') and cache_field in refs(ix.methods[c], 'field')),
                   'account-gated cache insertion')
    insert = unique((ix.methods[c] for c in calls(gated) if c[0] == queue_type and c[2:] == ((record,), 'V')),
                    'cache insertion')
    enqueue = unique((ix.methods[c] for c in calls(insert) if c[0] == queue_type and
                      ('Ljava/util/ArrayDeque;', 'addFirst', ('Ljava/lang/Object;',), 'V') in calls(ix.methods[c])),
                     'recent history deque')
    snapshot = unique((ix.methods[c] for c in calls(insert) if c[0] == queue_type
                       and any(t[0] == file_owner and t[2:] == ((LITE,), 'V') for t in calls(ix.methods[c]))),
                      'flush history snapshot')
    queue = unique((f for f in refs(enqueue, 'field') & refs(snapshot, 'field') if f[2] == 'Ljava/util/ArrayDeque;'),
                   'same records enqueued and flushed')
    body = list(insns(snapshot))
    copied = any(r[1] == 0x54 and r[3] == queue and
                 a[2] == 'call' and a[3][1:3] == ('addAll', ('Ljava/lang/Iterable;', 'Ljava/util/List;'))
                 and a[4] == (r[4][0], target[4][0]) and target[1] == 0x54
                 for r, target, a in zip(body, body[1:], body[2:]))
    if not copied:
        raise MissingEvidence('queue is not copied into the snapshot entries')
    write = unique((c for c in calls(snapshot) if c[0] == file_owner and c[2:] == ((LITE,), 'V')),
                   'asynchronous file writer')
    schedule = ix.methods[write]
    if ('Ljava/util/concurrent/Executor;', 'execute', ('Ljava/lang/Runnable;',), 'V') not in calls(schedule):
        raise MissingEvidence('file save is not scheduled')
    disk = unique((m for m in ix.anchor('string', 'writeProtoLiteToFile failed to write proto:') if m.owner == file_owner),
                  'versioned write-to-file implementation')
    task = unique((ix.methods[c] for c in calls(schedule) if c[1] == '<init>' and
                   any(t.name == 'run' and sig(disk) in calls(t) for t in ix.classes[c[0]].methods)),
                  'submitted file-saving task')
    write_to = (LITE, 'writeTo', ('Ljava/io/OutputStream;',), 'V')
    sink = unique((c for c in calls(disk) if c in ix.methods and c[0] == file_owner and write_to in calls(ix.methods[c])),
                  'file stream receives serialized history')
    if not any(c[3] == 'Ljava/io/FileOutputStream;' for c in calls(ix.methods[sink])):
        raise MissingEvidence('no file output stream')
    chain = [sig(writer), getter, formatter, feature, data, case, submit, sig(gated), sig(insert), sig(enqueue),
             queue, sig(snapshot), write, sig(task), sig(disk), sink, write_to]
    return {'cache': CACHE, 'placeVariant': 4, 'queryVariant': 5, 'featureStorePC': feature_pc,
            'placeFeatureField': descriptor(feature), 'textWriter': descriptor(sig(text)),
            'chain': [descriptor(r) for r in chain]}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('apks', nargs='+', type=Path)
    args = parser.parse_args()
    paths = apk_paths(args.apks)
    ix = Index(paths)
    writer, reader = write_history(ix), read_history(ix)
    if writer['placeFeatureField'] != reader['historyFeatureString']:
        raise MissingEvidence('write and reopen paths refer to different place ID fields')
    print(json.dumps({'schema': 1, 'apks': identify(paths)['apks'],
                      'write': writer, 'read': reader}, indent=2))


if __name__ == '__main__':
    main()
