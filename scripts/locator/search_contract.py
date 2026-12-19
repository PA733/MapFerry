"""Reviewed changes in Maps search signatures, in the reference namespace."""

RECENT = "ayqz#f(java.lang.String,java.lang.String,cjwe,cjbm)"
RECENT_POINT = "ayqz#f(java.lang.String,java.lang.String,cjwe,cjbm,bkas)"
SUGGEST = "aymv#a(crbx,io.grpc.Status$Code,boolean,java.util.List)"
SUGGEST_COMPACT = "aymv#a(crbx,io.grpc.Status$Code,boolean)"


def target_contract(contract, methods):
    """26.51 has one concrete suggestion model and a three-argument callback."""
    changes = {}
    classes = contract["classes"]
    if SUGGEST_COMPACT in methods:
        changes[SUGGEST] = SUGGEST_COMPACT
        classes = [name for name in classes if name != "aymt"]
    if RECENT_POINT in methods:
        changes[RECENT] = RECENT_POINT
    return {**contract, "classes": classes, "methods": [changes.get(k, k) for k in contract["methods"]]}
