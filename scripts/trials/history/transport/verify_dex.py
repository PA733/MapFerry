#!/usr/bin/env python3
"""Check the success callback and protobuf fields used by the 26.49 detail transport trial."""
import argparse
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[3] / 'locator'))
from dex import iter_classes
from locate import identify
from relations import descriptor, insns, overwrites, sig

BASE = 'c2fd696ae51797982cf053ca9c73033d77c721a87c2beec5f3e90fa2b87a6c6b'
OBJ = 'Ljava/lang/Object;'
STATUS = 'Lio/grpc/Status$Code;'
FIELDS = {
    'Latlo;': 'm:Lcfts; i:Z l:Laxkb; j:Lbvzz; p:Latll; q:Latlj; f:' + STATUS,
    'Lbvzz;': 'b:' + OBJ + ' c:' + OBJ, 'Lasya;': 'c:Lasyb; a:Layej;',
    'Lasyb;': 'g:Ljava/util/Map;', 'Latlq;': 'e:Laxma;', 'Lcrbs;': 'd:Lcnry;',
    'Lcftt;': 'a:Lcftt; b:I c:Lcqyu;', 'Lcqyu;': 'S:Z', 'Lbkas;': 'a:D b:D', 'Lbkal;': 'b:J c:J',
    'Lcfts;': 'b:I d:Ljava/lang/String; f:Lckxw;', 'Lckxw;': 'b:I c:Lccnl;', 'Lccnl;': 'b:I c:Ljava/lang/String;',
}
METHODS = {
    'Laxkb;': 'q()Z', 'Lasya;': 'c()V', 'Latlo;': 'a()V b()V c()V',
    'Latlm;': '<init>(Latlo;)V a(Lcftt;' + STATUS + ')V',
    'Lcnrh;': 'parseFrom(Lcnrh;[B)Lcnrh;', 'Lcnpm;': 'toByteArray()[B',
    'Lool;': '<init>()V N(Lcqyu;)V a()Looi;',
    'Looi;': 'aQ()Ljava/lang/String; bq(Z)Ljava/lang/String; bF()Ljava/util/List; u()Lbkas; t()Lbkal;',
    'Lbkal;': 'f(Ljava/lang/String;)Lbkal;',
}


def reflection_shapes(classes):
    private = {('Latlo;', n) for n in ('m', 'l', 'p', 'q')} | {('Latlq;', 'e')}
    for owner, members in FIELDS.items():
        for member in members.split():
            field, = (f for f in classes[owner].fields if member == f.name + ':' + f.type)
            if (owner, field.name) not in private and not field.access & 1:
                raise ValueError(f'Field inaccessible to getField: {owner}{member}')
    for owner, members in METHODS.items():
        available = {descriptor(sig(m)).split('->')[1] for m in classes[owner].methods if m.access & 1}
        if not set(members.split()) <= available:
            raise ValueError(f'Missing public method on {owner}: {set(members.split()) - available}')
    if classes['Lcnrh;'].superclass != 'Lcnpm;':
        raise ValueError('Serializer no longer inherited')
    clinit, = (m for m in classes[STATUS].methods if m.name == '<clinit>')
    if not any(k == 'string' and v == 'UNAVAILABLE' for _, k, v in clinit.instructions()):
        raise ValueError('UNAVAILABLE enum name absent')


def wire_field(cls, tag):
    """Read the prefix of the generated lite message-info table up through the requested field."""
    method = next(m for m in cls.methods if m.name == 'dynamicMethod')
    strings = [v for _, k, v in method.instructions() if k == 'string']
    info, = (tuple(map(ord, s)) for s in strings if s and ord(s[0]) in (1, 4))
    if info[2] != 0:
        raise ValueError('Unexpected oneof in message header')
    names = [s for s in strings if s in {field.name for field in cls.fields}]
    index, offset = info[3], 10  # skip presence-bit words in the object table
    while offset < len(info):
        number, flags = info[offset:offset + 2]
        kind = flags & 255
        if kind not in (7, 8, 9, 26):  # bool, string, message, repeated string use one object slot
            raise ValueError('Unexpected field before verified tag')
        if number == tag:
            return names[index], kind
        offset += 2 + bool(flags & 0x1000)
        index += 1
    raise ValueError(f'Missing wire field {tag}')


def verify(apk):
    digest = identify([apk])['apks'][0]['sha256']
    if digest != BASE:
        raise ValueError('The trial is pinned to the Maps 26.49 code APK')
    owners = set(FIELDS) | set(METHODS) | {STATUS}
    classes = {c.name: c for c in iter_classes([apk]) if c.name in owners}
    reflection_shapes(classes)
    if wire_field(classes['Lcftt;'], 1) != ('c', 9) or wire_field(classes['Lcqyu;'], 16) != ('S', 7):
        raise ValueError('Unexpected response protobuf layout')

    def method(owner, name, *params):
        return next(m for m in classes[owner].methods if m.name == name and m.params == params)

    def check(m, expected):
        actual = {pc: (op, descriptor(v) if k in ('call', 'field') else v, regs)
                  for pc, op, k, v, regs in insns(m)}
        for pc, op, ref, regs in expected:
            if actual.get(pc) != (op, ref, regs):
                raise ValueError(f'{descriptor(sig(m))} at {pc}: {actual.get(pc)}')

    detail, status = 'Lcftt;', 'Lio/grpc/Status$Code;'
    accept = method('Latlm;', 'a', detail, status)
    finish, stop = method('Latlo;', 'b'), method('Latlo;', 'a')
    forward = method('Lbvzz;', 'e', detail, status, 'Z')
    decode = method('Latlq;', 'b', detail)
    load = method('Lool;', 'N', 'Lcqyu;')
    build = method('Lool;', 'a')
    copy = method('Looi;', 'm')
    success = 'Lasto;->a(Looi;)V'
    # A live handle and non-null response take the success arm inside the handle's monitor.
    check(accept, [(0, 0x54, 'Latlm;->a:Latlo;', (1, 1)), (2, 0x1d, None, (1,)),
                   (3, 0x55, 'Latlo;->i:Z', (0, 1)), (5, 0x39, None, (0,)),
                   (7, 0x38, None, (2,)), (9, 0x5b, 'Latlo;->e:Lcftt;', (2, 1)),
                   (11, 0x6e, descriptor(sig(finish)), (1,))])
    check(stop, [(1, 0x12, 1, (0,)), (2, 0x5c, 'Latlo;->i:Z', (0, 1)),
                 (8, 0x6e, 'Latll;->a()V', (0,)), (15, 0x6e, 'Latlj;->a()V', (0,))])
    check(finish, [(1, 0x55, 'Latlo;->i:Z', (0, 5)), (3, 0x39, None, (0,)),
                   (5, 0x6e, descriptor(sig(stop)), (5,)), (8, 0x54, 'Latlo;->e:Lcftt;', (0, 5)),
                   (14, 0x12, 0, (3,)), (15, 0x12, 0, (4,)), (16, 0x38, None, (0,)),
                   (18, 0x54, 'Latlo;->j:Lbvzz;', (1, 5)), (20, 0x6e, descriptor(sig(forward)), (1, 0, 4, 3))])
    check(decode, [(0, 0x52, 'Lcftt;->b:I', (0, 4)), (38, 0x54, 'Lcftt;->c:Lcqyu;', (1, 4)),
                   (44, 0x6e, descriptor(sig(load)), (0, 1)), (196, 0x6e, descriptor(sig(build)), (0,)),
                   (199, 0x0c, None, (3,)), (205, 0x11, None, (3,))])
    check(forward, [(0, 0x38, None, (2,)), (2, 0x39, None, (3,)),
                    (8, 0x6e, descriptor(sig(decode)), (0, 2)), (11, 0x0c, None, (2,)),
                    (16, 0x6e, descriptor(sig(copy)), (2,)), (19, 0x0c, None, (2,)),
                    (22, 0x6e, descriptor(sig(build)), (2,)), (25, 0x0c, None, (2,)),
                    (26, 0x54, 'Lbvzz;->b:Ljava/lang/Object;', (0, 1)), (28, 0x72, success, (0, 2))])
    check(load, [(7, 0x55, 'Lcqyu;->S:Z', (0, 4)), (9, 0x5c, 'Lool;->g:Z', (0, 3))])
    check(copy, [(12, 0x55, 'Looi;->c:Z', (1, 5)), (14, 0x5c, 'Lool;->g:Z', (1, 0))])
    ctor, = (m for m in classes['Looi;'].methods if m.name == '<init>')
    check(build, [(2347, 0x55, 'Lool;->g:Z', (12, 0)),
                  (2580, 0x76, descriptor(sig(ctor)), tuple(range(8, 57)))])
    if any(overwrites(r, 12) for r in insns(build) if 2347 < r[0] < 2580):
        raise ValueError('Loaded flag overwritten before immutable model construction')
    # Constructor p4 holds the loaded flag (v12 relative to the invoke-range base v8).
    check(ctor, [(36, 0x5c, 'Looi;->c:Z', (15, 11))])
    # The native caller publishes only after h() starts the handle and returns it.
    factory = method('Lasyb;', 'h', 'Looi;', 'Lcabb;', 'Lasto;', 'Latlq;', 'Lasss;')
    handle_ctor, = (m for m in classes['Latlo;'].methods if m.name == '<init>')
    check(factory, [(58, 0x76, descriptor(sig(handle_ctor)), tuple(range(11))),
                    (61, 0x6e, 'Latlo;->c()V', (0,)), (64, 0x11, None, (0,))])
    delegate_ctor = method('Lbvzz;', '<init>', OBJ, OBJ, OBJ, '[B')
    check(delegate_ctor, [(0, 0x5b, 'Lbvzz;->c:' + OBJ, (1, 0)),
                          (2, 0x5b, 'Lbvzz;->b:' + OBJ, (2, 0))])
    attach = method('Latlq;', 'd', 'Laxma;')
    check(attach, [(1, 0x5b, 'Latlq;->e:Laxma;', (1, 0))])
    indexed = method('Lasyb;', 'f', 'Lasss;')
    check(indexed, [(92, 0x76, descriptor(sig(factory)), (1, 2, 3, 4, 5, 6)), (95, 0x0c, None, (8,)),
                    (101, 0x54, 'Lasyb;->g:Ljava/util/Map;', (3, 1)), (103, 0x54, 'Lasss;->a:Layej;', (4, 5)),
                    (105, 0x72, 'Ljava/util/Map;->put(' + OBJ * 2 + ')' + OBJ, (3, 4, 8))])
    attached = [method('Lasyb;', 'b', 'Lasto;', 'Lasss;'), method('Lasyb;', 'g', 'Lcabb;', 'Lasto;', 'Lasss;')]
    for starter, pc in zip(attached, [32, 43]):
        check(starter, [(pc, 0x76, descriptor(sig(factory)), (1, 2, 3, 4, 5, 6)), (pc + 3, 0x0c, None, (7,)),
                        (pc + 4, 0x6e, descriptor(sig(attach)), (5, 7))])
    detach = method('Lasya;', 'c')
    check(detach, [(0, 0x54, 'Lasya;->c:Lasyb;', (0, 2)), (2, 0x1d, None, (0,)),
                   (3, 0x54, 'Lasyb;->g:Ljava/util/Map;', (1, 0)), (5, 0x54, 'Lasya;->a:Layej;', (2, 2)),
                   (7, 0x72, 'Ljava/util/Map;->remove(' + OBJ + ')' + OBJ, (1, 2))])
    return {'baseSha256': digest,
            'wireFields': {'1': 'Lcftt;->c:Lcqyu;', '1.16': 'Lcqyu;->S:Z'},
            'receive': descriptor(sig(accept)), 'finish': descriptor(sig(finish)),
            'finishCallsInOrder': [descriptor(sig(stop)), descriptor(sig(forward))],
            'forwardCallsInOrder': [descriptor(sig(m)) for m in (decode, copy, build)] + [success],
            'completeFlag': ['Lcqyu;->S:Z', 'Lool;->g:Z', 'Looi;->c:Z'],
            'publicationAfterStart': {'factory': descriptor(sig(factory)), 'map': descriptor(sig(indexed)),
                                      'attached': [descriptor(sig(m)) for m in attached],
                                      'attachmentSetter': descriptor(sig(attach)), 'mapRemoval': descriptor(sig(detach))}}


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('apk', type=Path)
    print(json.dumps(verify(parser.parse_args().apk), indent=2))
