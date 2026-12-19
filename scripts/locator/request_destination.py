"""Follow the Maps loading destination's persisted reference back to its search request."""

if __package__:
    from .relations import MissingEvidence, descriptor, insns, overwrites, refs, sig, unique
else:
    from relations import MissingEvidence, descriptor, insns, overwrites, refs, sig, unique


def _current_request_reaches_execute(body, after, current, execute, receiver=None):
    """A call to the subscriber getter must feed the final request argument."""
    active = None
    for i in range(after, len(body)):
        row = body[i]
        if (i and body[i - 1][3] == current and row[1] == 0x0c
                and (receiver is None or body[i - 1][4] == (receiver,))):
            active = row[4][0]
        elif active is not None:
            if row[3] == execute and row[4][-1] == active:
                return True
            if overwrites(row, active):
                active = None
    return False


def _subscriber_start(ix, body, assigned, current, execute):
    """26.51 moves the streaming send into start() on the subscriber that got the holder."""
    receiver = body[assigned][4][1]
    starts = set()
    for row in body[assigned + 1:]:
        if overwrites(row, receiver) or (row[1] == 0x5b and row[3] == body[assigned][3]):
            break
        call = row[3]
        if (row[1] not in (0x6e, 0x74) or row[4][0] != receiver or call[0] != current[0]
                or call[3] != "V" or call not in ix.methods):
            continue
        method = ix.methods[call]
        if "SearchStreamingOrchestratorImpl.start" not in refs(method, "string"):
            continue
        registers, incoming, _ = method.code_units()
        if _current_request_reaches_execute(list(insns(method)), 0, current, execute,
                                            registers - incoming):
            starts.add(call)
    return unique(starts, "subscriber start passing the current request to the controller")


def request_destination(ix, execute):
    request = execute[2][0]
    loading = unique((m.owner for m in ix.anchor("string", "SearchStreamingLoadingFragment.onStart")),
                     "search loading fragment")
    subscribed = unique((m for m in ix.anchor("string", "SearchStreamingOrchestratorImpl.searchComplete")
                         if m.params == (request,)), "loading subscriber")
    clicked = unique(ix.anchor("string", "handleSearchResultClick but no top fragment active search request."),
                     "active search result handler")
    container = unique((c for c in refs(clicked, "call") if c[0] == clicked.owner and not c[2]
                        and any(v[1] == 0x72 and v[3][2] == () and v[3][3] == c[3]
                                for v in insns(ix.methods[c]))), "active result reference accessor")
    top_accessor = unique((c for c in refs(ix.methods[container], "call") if c[0] == clicked.owner),
                          "primary fragment accessor")
    body = list(insns(ix.methods[top_accessor]))
    if [v[1] for v in body] != [0x54, 0x62, 0x6e, 0x0c, 0x11]:
        raise MissingEvidence("unsupported primary fragment selection")
    activity, slot, top = (r[3] for r in body[:3])
    if not (top[0] == activity[2] and top[2] == (slot[2],) and top[3] == top_accessor[3]
            and body[2][4] == (body[0][4][0], body[1][4][0]) and body[3][4] == body[4][4]):
        raise MissingEvidence("primary fragment lookup moved")
    activity_field = unique(((f.owner, f.name, f.type) for f in ix.classes[subscribed.owner].fields
                             if f.type == activity[2] and not f.access & 8),
                            "loading subscriber activity")

    load = unique((m for m in ix.anchor("string", "Search request in searchRequestRef should not be null.")
                   if m.owner == loading and m.returns == request), "loading request accessor")
    body = list(insns(load))
    holder, get = (r[3] for r in body[:2])
    if not (body[0][1] == 0x54 and body[1][1] == 0x6e and holder[0] == loading and holder[2] == get[0]
            and get[2:] == ((), "Ljava/io/Serializable;") and body[1][4] == (body[0][4][0],)
            and request in refs(load, "type")):
        raise MissingEvidence("loading request reference is not a direct read")
    access = ix.methods[get]
    registers, incoming, _ = access.code_units()
    getter = list(insns(access))
    # The host getter waits for initialization. On the main looper the adapter
    # reads the same payload under the holder monitor, without invoking wait().
    stored = unique((r[3] for n, r in enumerate(getter[:-2]) if r[1] == 0x54 and
                     r[3][0] == holder[2] and r[3][2] == "Ljava/io/Serializable;" and
                     r[4][1] == registers - incoming and getter[n + 1][1] == 0x1e and
                     getter[n + 2][1] == 0x11 and getter[n + 2][4] == (r[4][0],)),
                    "loading request reference contents")
    create = unique((m for m in ix.anchor("string", "SearchStreamingLoadingFragment.onCreate")
                     if m.owner == loading), "loading fragment creation")
    if "searchRequest" not in refs(create, "string") or not any(r[1] == 0x5b and r[3] == holder for r in insns(create)):
        raise MissingEvidence("loading fragment did not restore the request reference")
    current = unique((m for m in ix.classes[subscribed.owner].methods if m.params == ()
                      and m.returns == request and get in refs(m, "call")), "subscriber current request")
    current_ref = unique((r[3] for r in insns(current) if r[1] == 0x54 and r[3][2] == holder[2]),
                         "subscriber request reference")
    submit = unique((m for m in ix.classes[clicked.owner].methods
                     if m.code_offset and loading in refs(m, "type") and execute in refs(m, "call")),
                    "request dispatch creating the loading fragment")
    body = list(insns(submit))

    def locate(predicate, role):
        return unique((j for j, r in enumerate(body) if predicate(r)), role)

    new = locate(lambda r: r[1] == 0x22 and r[3] == loading, "new loading destination")
    put = locate(lambda r: r[2] == "call" and r[3][2] == ("Landroid/os/Bundle;", "Ljava/lang/String;", "Ljava/io/Serializable;"),
                 "loading request saved to arguments")
    attach = locate(lambda r: r[2] == "call" and r[3][2] == ("Landroid/os/Bundle;",)
                    and r[4] == (body[new][4][0], body[put][4][1]), "loading destination received arguments")
    ref_constructor = locate(lambda r: r[2] == "call" and r[3][0] == holder[2] and r[3][1] == "<init>"
                             and "Ljava/io/Serializable;" in r[3][2], "construction of loading request reference")
    cref = body[ref_constructor]
    payload = cref[4][cref[3][2].index("Ljava/io/Serializable;") + 1]
    assigned = locate(lambda r: r[1] == 0x5b and r[3] == current_ref and r[4][0] == cref[4][0],
                      "same holder in loading destination and subscriber")
    if (cref[4][0] != body[put][4][-1] or not ref_constructor < new < put < attach < assigned
            or any(overwrites(r, cref[4][0]) for r in body[ref_constructor + 1:assigned])
            or not any(r[3] == execute and r[4][-1] == payload for r in body[attach + 1:])):
        raise MissingEvidence("loading destination is not backed by the host request")
    extra = {}
    if not _current_request_reaches_execute(body, assigned + 1, sig(current), execute):
        extra["streamingStart"] = descriptor(_subscriber_start(ix, body, assigned, sig(current), execute))
    return dict(presentationActivity=descriptor(activity_field), primarySlot=descriptor(slot),
                primaryFragment=descriptor(top), loadingRequestRef=descriptor(holder), readRequestRef=descriptor(get),
                heldRequestValue=descriptor(stored), **extra)
