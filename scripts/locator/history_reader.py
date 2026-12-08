"""Prove how Maps reopens concrete recent places and how their cache keys are derived."""
if __package__:
    from .relations import STRING, MissingEvidence, descriptor, insns, overwrites, refs, sig, unique
else:
    from relations import STRING, MissingEvidence, descriptor, insns, overwrites, refs, sig, unique


def reads_into_call(body, field=None):
    """Direct object-field read immediately used as an invocation argument."""
    for read, use in zip(body, body[1:]):
        if read[1] == 0x54 and use[2] == "call" and read[4][0] in use[4]:
            if field is None or read[3] == field:
                yield read, use


def place_card_route(body, setter):
    """Builder model goes into the same card arguments later passed to the launcher."""
    paths = set()
    for i in range(len(body) - 2):
        make, result, receive = body[i:i+3]
        if not (make[2] == "call" and make[3][0] == setter[0] and not make[3][2]
                and result[1] == 0x0c and receive[2] == "call"
                and receive[3][2:] == ((make[3][3],), "V") and receive[4][1:] == result[4]):
            continue
        builder = make[4][0]
        for previous in reversed(body[:i]):
            if previous[3] == setter and previous[4][0] == builder:
                break
            if overwrites(previous, builder):
                break
        else:
            continue
        if previous[3] != setter:
            continue
        card = receive[4][0]
        for command in body[i+3:]:
            if (command[2] == "call" and command[3][2:] == ((receive[3][0], "Z"), "V")
                    and command[4][1:2] == (card,)):
                paths.add((make[3], receive[3], command[3]))
                break
            if overwrites(command, card):
                break
    return unique(paths, "history model delivered to a place card")


def read_history(ix):
    place_click = unique(ix.anchor("string", "RecentHistoryPlaceClicked"), "concrete recent click")
    text_click = unique(ix.anchor("string", "RecentHistorySearchClicked"), "text recent click")
    routes = [ref for ref in refs(place_click, "call") if ref in ix.methods and ref[3] == "V"
              and len(ref[2]) == 3 and ref[2][1] == place_click.params[0]]
    found = set()
    for route in routes:
        body = list(insns(ix.methods[route]))
        for read, use in reads_into_call(body):
            field, parse = read[3], use[3]
            if field[0] != route[2][0] or field[2] != STRING or parse[2] != (STRING,):
                continue
            key_type = ix.classes.get(parse[3])
            if not key_type or [f.type for f in key_type.fields if not f.access & 8] != ["J", "J"]:
                continue
            for stored, setter in reads_into_call(body, field):
                ref = setter[3]
                if ref[2:] == ((STRING,), "V") and setter[4][1:] == (stored[4][0],):
                    found.add((route, field, parse, ref))
    route, field, parse, setter = unique(found, "place history string parsed as two longs and restored into model")
    build, set_card, show_card = place_card_route(list(insns(ix.methods[route])), setter)
    text_route = unique((ref for ref in refs(text_click, "call") if ref[0] == route[0]
                         and ref[2:] == ((STRING, STRING, text_click.params[0]), "V")), "text history dispatch")

    hex_string = ("Ljava/lang/Long;", "toHexString", ("J",), STRING)
    keys = set()
    for method in ix.anchor("string", "i:"):
        if method.returns != STRING or len(method.params) != 1:
            continue
        body = list(insns(method))
        if not any(call[3] == parse for _, call in reads_into_call(body, field)):
            continue
        for read, use in zip(body, body[1:]):
            reg = read[4][0]
            if (read[1] == 0x53 and read[3][0] == parse[3] and read[3][2] == "J"
                    and use[3] == hex_string and use[4] == (reg, reg + 1)):
                keys.add((sig(method), read[3]))
    dedupe, low = unique(keys, "recent place key from one long of the parsed feature")
    row = dedupe[2][0]
    place = field[0]
    member = unique((f.name for f in ix.classes[row].fields if f.type == "Ljava/lang/Object;" and not f.access & 8),
                    "history union value")
    body = list(insns(place_click))
    union = unique((read[3] for read, cast in zip(body, body[1:]) if
                    read[1] == 0x54 and read[3] == (row, member, "Ljava/lang/Object;")
                    and cast[1] == 0x1f and cast[3] == place and read[4][0] == cast[4][0]),
                   "history place value reaches the concrete row")
    # The cache's asynchronous read continuation accepts the decoded envelope, checks
    # its partition string, and forwards the repeated entries to its executor.
    store_ctor = unique(ix.anchor("string", "new_recent_history_cache_search"), "search history cache creation")
    codec_factory = unique((call for call in refs(store_ctor, "call")
                            if call[0] == store_ctor.owner and call[2][-1:] == (STRING,) and call[3] != "V"),
                           "history cache parser factory")
    codec = ix.methods[codec_factory]
    if not any(c[1] == "getParserForClass" and c[2] == ("Ljava/lang/Class;",) for c in refs(codec, "call")):
        raise MissingEvidence("recent history file parser")
    envelope = unique((ty for op, kind, ty in codec.instructions() if op == 0x1c and kind == "type"),
                      "recent cache envelope")
    store_type = codec_factory[3]
    receivers = set()
    for loader in ix.classes[dedupe[0]].methods:
        calls = refs(loader, "call")
        if not any(c[0] == store_type and c[2:] == (("Ljava/util/function/Consumer;",), "V") for c in calls):
            continue
        for constructor in calls:
            if constructor[1] != "<init>" or constructor[0] not in ix.classes:
                continue
            for callback in ix.classes[constructor[0]].methods:
                if callback.name != "accept" or callback.params != ("Ljava/lang/Object;",):
                    continue
                reads = refs(callback, "field")
                if (any(f[0] == envelope and f[2] == STRING for f in reads)
                        and any(f[0] == envelope and f[2] != STRING and f[2].startswith("L") for f in reads)
                        and ("Ljava/util/concurrent/Executor;", "execute", ("Ljava/lang/Runnable;",), "V")
                        in refs(callback, "call")):
                    receivers.add((sig(loader), sig(callback)))
    loader, receiver = unique(receivers, "file deserialization continuation")
    return {k: descriptor(v) for k, v in {
        "concreteHistoryClick": sig(place_click), "placeDispatch": route, "placeRecordUnion": union,
        "historyFeatureString": field, "featureParser": parse, "restoreFeatureOnBuilder": setter,
        "buildHistoryPlace": build, "setCardPlace": set_card, "showPlaceCard": show_card,
        "recentDedupe": dedupe, "dedupeFeatureHalf": low, "textHistoryClick": sig(text_click),
        "textDispatch": text_route, "cacheParserFactory": codec_factory, "cacheRead": loader,
        "cacheReadContinuation": receiver,
    }.items()}
