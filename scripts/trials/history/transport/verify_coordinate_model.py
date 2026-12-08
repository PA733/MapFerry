#!/usr/bin/env python3
"""Check which Maps 26.49 consumers share the placemark's coordinate and which consume an identity string."""
import argparse
import hashlib
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[3] / "locator"))
from dex import iter_classes
from relations import descriptor, sig

BASE = "c2fd696ae51797982cf053ca9c73033d77c721a87c2beec5f3e90fa2b87a6c6b"
POINT = "Looi;->u()Lbkas;"
SOURCE = "Lcqyu;->g:Lcefu;"
TOKEN = "Lccnl;->g:Ljava/lang/String;"
ROWS = {
    "searchResponseRows": ("Lawms;->ap(Lcrbs;Landroid/app/Application;Ljava/lang/String;Laxlv;)Lawmq;",
                           ["Lcrbs;->d:Lcnry;", "Ljava/util/Iterator;->next()Ljava/lang/Object;",
                            "Lawms;->an(Lcqyu;Landroid/app/Application;Ljava/lang/String;Lckas;)Looi;"]),
    "searchRowDecode": ("Lawms;->an(Lcqyu;Landroid/app/Application;Ljava/lang/String;Lckas;)Looi;",
                        ["Lawms;->ao(Lcqyu;Ljava/lang/String;Lckas;)Lool;", "Lool;->a()Looi;"]),
    "searchModelLoad": ("Lawms;->ao(Lcqyu;Ljava/lang/String;Lckas;)Lool;", ["Lool;->N(Lcqyu;)V"]),
    "detailsResponseLoad": ("Latlq;->b(Lcftt;)Looi;", ["Lcftt;->c:Lcqyu;", "Lool;->N(Lcqyu;)V", "Lool;->a()Looi;"]),
    "sharedPlaceBuilder": ("Lool;->N(Lcqyu;)V", ["Looz;->S:Lcqyu;"]),
    "primaryPoint": (POINT, ["Looi;->af:Lbkas;", "Looi;->ay()Lcqyu;", SOURCE, "Lbkas;->e(Lcefu;)Lbkas;",
                              "Looi;->af:Lbkas;"]),
    "decodeDegrees": ("Lbkas;->e(Lcefu;)Lbkas;", ["Lcefu;->d:D", "Lcefu;->c:D", "Lbkas;-><init>(DD)V"]),
    "recentPlaceWrite": ("Lbbiw;->i(Looi;I)V", [POINT, "Lbkas;->p()Lcjzf;", "Lcjza;->h:Lcjzf;"]),
    "distancePredicate": ("Lmet;->b(Looi;)Z", [POINT, "Lajua;->p()Lbkas;", "Lbkaq;->c(Lbkas;Lbkas;)D"]),
    "nativeWaypoint": ("Lrkh;->j()Lbkas;", [POINT, "Lyjm;->m()Lbkas;"]),
    "waypointBuilder": ("Lojk;->N(Looi;Lyjm;)Lyjm;", ["Looi;->s:Lbkas;", POINT, "Lyjl;->e:Lbkas;"]),
    "activeCardPoint": ("Lasnx;->bE(Z)V", [POINT, "Lasnx;->dq:Lbkas;", "Lasnf;->b(Looi;Lbkas;Z)V"]),
    "shareUri": ("Laenh;->y(Looi;)V", [POINT, "geo:", POINT]),
    "coordinateIdentity": ("Looe;->d()Ljava/lang/String;", [TOKEN, "Ljava/lang/String;->isEmpty()Z", TOKEN]),
}


def scan(apk):
    with apk.open("rb") as file:
        if hashlib.file_digest(file, "sha256").hexdigest() != BASE:
            raise ValueError("The exact Maps 26.49 reference base APK is required")
    names = {method.split("->", 1)[0] for method, _ in ROWS.values()} | {"Lcqyu;", "Latlq;"}
    classes = {c.name: c for c in iter_classes([apk]) if c.name in names}
    methods = {descriptor(sig(m)): m for c in classes.values() for m in c.methods}
    direct_points = [f.name for f in classes["Lcqyu;"].fields if f.type == "Lcefu;"]
    if direct_points != ["g"]:
        raise ValueError(f"Unexpected set of direct placemark coordinate fields {direct_points}")
    ctor, = [m for m in classes["Latlq;"].methods if m.name == "<init>" and len(m.params) == 30]
    checks = dict(ROWS)
    checks["detailsCoordinateIdentity"] = (descriptor(sig(ctor)), [
        "Lcqxf;->x:Z", TOKEN, TOKEN, "Lcfts;->f:Lckxw;", TOKEN, "Lcfts;->e:Ljava/lang/String;"])
    evidence = {}
    for role, (signature, anchors) in checks.items():
        insns = [(pc, value if kind == "string" else descriptor(value)) for pc, _, kind, value
                 in methods[signature].instruction_offsets() if kind in {"call", "field", "string"}]
        if role in {"primaryPoint", "activeCardPoint", "recentPlaceWrite", "distancePredicate", "nativeWaypoint"}:
            if TOKEN in (value for pc, value in insns):
                raise ValueError(f"{signature} also reads the coordinate lookup token")
        cursor = iter(insns)
        chain = []
        for anchor in anchors:
            offset = next((pc for pc, value in cursor if value == anchor), None)
            if offset is None:
                raise ValueError(f"Missing {anchor} in {signature}")
            chain.append({"dexCodeUnit": offset, "member": anchor})
        evidence[role] = {"method": signature, "orderedReferences": chain}
    return {"baseSha256": BASE, "mapsVersionCode": 1068916962, "directCefuFieldsInPlacemark": direct_points,
            "evidence": evidence, "scope": "Static instructions of the selected original APK. No device or network."}


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("apk", type=Path)
    cli.add_argument("--output", type=Path)
    args = cli.parse_args()
    result = json.dumps(scan(args.apk), indent=2) + "\n"
    if args.output:
        args.output.write_text(result)
    else:
        print(result, end="")
