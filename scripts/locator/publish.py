#!/usr/bin/env python3
"""Package a Maps profile after static bindings, independent DEX paths and native controls agree."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys
import tempfile

if __package__:
    from .apk_install_identity import read_install_identities
    from .dex import apk_paths
    from .observe import PHASES, observe_passed
    from .search_contract import RECENT, RECENT_POINT, target_contract
else:
    from apk_install_identity import read_install_identities
    from dex import apk_paths
    from observe import PHASES, observe_passed
    from search_contract import RECENT, RECENT_POINT, target_contract

HERE = Path(__file__).resolve().parent
ASSETS = HERE.parents[1] / "app/src/main/assets/locator/verified"

# The native control experiment needs editor and history members. The installed
# adapter reads the committed action at the transport boundary instead.
OBSERVATION_ONLY = {"aymz", "ayod", "ayps", "ayqz", "aysq", "ayyp", "cjwe"}


def runtime_bindings(profile):
    return {kind: {key: value for key, value in profile[kind].items()
                   if key.split("#", 1)[0] not in OBSERVATION_ONLY}
            for kind in ("classes", "methods", "fields")}


# The independently discovered consumption paths must end at the members the
# adapter or its independent controls use. Include the signature to detect overloads.
ROLES = {
    "recent_click": ("recent", "ayyp#n(bdor)", "(Lbdor;)V"),
    "recent_dispatch": ("recent", RECENT,
                        "(Ljava/lang/String;Ljava/lang/String;Lcjwe;Lcjbm;)V"),
    "request_origin": ("recent", "crbo#w", ":Lcjbm;"),
    "execute": ("recent", "awnr#e(awmp)", "(Lawmp;)V"),
    "active_request": ("delivery", "awnr#k", ":Lawmp;"),
    "complete": ("delivery", "awnr#c(crbs,io.grpc.Status$Code,boolean)", "(Lcrbs;Lio/grpc/Status$Code;Z)V"),
    "request_proto": ("delivery", "awmp#d()", "()Lcrbo;"),
    "plain_text_predicate": ("plain_text", "awmp#h()", "()Z"),
    "coordinate_identity_ctor": ("identity", "cndb#<init>(double,double,int)", "(DDI)V"),
    "keyboard_submit": ("delivery", "aymz#b(ayps,bdor)", "(Layps;Lbdor;)V"),
    "card_title": ("card", "ooi#aQ()", "()Ljava/lang/String;"),
    "toolbar_title": ("card", "ooi#bq(boolean)", "(Z)Ljava/lang/String;"),
    "card_builder_field": ("card", "ool#w", ":Ljava/lang/String;"),
    "toolbar_builder_field": ("card", "ool#x", ":Ljava/lang/String;"),
    "row_title": ("card", "cqyu#l", ":Ljava/lang/String;"),
    "selected_activate": ("selected_pin", "asnx#bE(boolean)", "(Z)V"),
    "selected_place": ("selected_pin", "asnx#h()", "()Looi;"),
    "selected_cache": ("selected_pin", "asnx#dq", ":Lbkas;"),
    "selected_controller": ("selected_pin", "asnx#bx", ":Lasnd;"),
    "selected_layer": ("selected_pin", "asnd#c", ":Lasnf;"),
    "selected_map": ("selected_pin", "asnf#h", ":Lbkhv;"),
    "selected_active": ("selected_pin", "nzg#aO", ":Z"),
    "selected_view": ("selected_pin", "ai#Q", ":Landroid/view/View;"),
}


def require(condition, message):
    if not condition:
        raise ValueError(message)


def read_report(path):
    raw = path.read_bytes()
    value = json.loads(raw)
    require(isinstance(value, dict) and value.get("schema") == 1, f"unsupported report {path}")
    return value, hashlib.sha256(raw).hexdigest()


def role_descriptor(key, signature, profile):
    owner = key.split("#")[0]
    classes = profile["classes"]

    def relocated(match):
        name = match[1].replace("/", ".")
        return "L" + classes.get(name, name).replace(".", "/") + ";"

    kind = "methods" if "(" in key else "fields"
    return ("L" + classes[owner].replace(".", "/") + ";->" + profile[kind][key] +
            re.sub(r"L([^;]+);", relocated, signature))


def assemble(profile, relations, observation, digests, contract):
    require(profile.get("unresolved") == {}, "static report has unresolved bindings")
    contract = target_contract(contract, profile["methods"])
    for kind in ("classes", "methods", "fields"):
        bindings = profile[kind]
        require(isinstance(bindings, dict) and set(bindings) == set(contract[kind]),
                f"static report does not cover this module's {kind}")
        require(all(isinstance(v, str) and v and not v.isspace() for v in bindings.values()),
                f"invalid name in {kind}")
        require(set(profile["evidence"][kind]) == set(bindings), f"incomplete {kind} evidence")
    classes = profile["classes"]
    require(len(classes) == len(set(classes.values())), "two baseline types map to one target")

    hashes = sorted(a["sha256"] for a in profile["target"]["apks"])
    require(hashes and len(set(hashes)) == len(hashes) and
            all(re.fullmatch(r"[a-f0-9]{64}", h) for h in hashes), "invalid APK digests")
    require(relations.get("apk_sha256") == hashes, "DEX paths describe a different APK set")
    require(relations.get("status") == "complete" and relations.get("issues") == []
            and relations.get("adapter_issues") == [],
            "recent-search and title paths are incomplete")
    for name, (chain, key, signature) in ROLES.items():
        if key == RECENT and RECENT_POINT in profile["methods"]:
            key, signature = RECENT_POINT, "(Ljava/lang/String;Ljava/lang/String;Lcjwe;Lcjbm;Lbkas;)V"
        role = relations["roles"].get(name)
        require(role == role_descriptor(key, signature, profile) and role in relations["chains"][chain],
                f"independent {name} disagrees with adapter mapping")

    for name in ("list_model_update", "list_render"):
        require(relations["roles"].get(name) in relations["chains"]["delivery"],
                f"missing {name} in result delivery")
    require(observation.get("target") == profile["target"] and
            observation.get("profileSha256") == digests["profile"], "observation targets a different profile")
    keyword = observation.get("keyword")
    require(keyword in ("广州塔", "星巴克"), "expected a fixed public keyword")
    require(observation.get("passed") is True, "native controls did not pass")
    for phase in PHASES:
        item = observation["phases"][phase]
        require(item.get("keyword") == keyword, "mixed control keywords")
        if phase == "place" and item["ui"].get("featureIdentityConfirmed"):
            from lsposed_trial import feature_symbols
            from probe_ui import confirm_feature_identity
            require(observation.get("featureRelationsSha256") == digests["relations"] and
                    bool(feature_symbols(relations)) and confirm_feature_identity(item["ui"], item["trace"]),
                    "uncorroborated native place identity")
        require(item.get("passed") is True and observe_passed(phase, item["ui"], item["trace"]),
                f"incomplete {phase} control")
    code = observation["versionCode"]
    require(type(code) is int and 0 < code <= 0x7fffffffffffffff, "invalid installed Maps versionCode")
    return {"schema": 1, "versionCode": code, "apkSha256": hashes, "evidenceSha256": digests,
            **runtime_bindings(profile)}


def bind_install_identities(asset, identities):
    """Each signing-block identity and its full-file digest come from the same open APK."""
    require(sorted(identities) == asset["apkSha256"], "APK inputs differ from the observed installation")
    tokens = list(identities.values())
    require(all(t is None or isinstance(t, str) and re.fullmatch(r"[1-9][0-9]*:[a-f0-9]{64}", t)
                for t in tokens), "invalid APK signing-block identity")
    if None not in tokens:
        asset["apkInstallIdentity"] = sorted(tokens)


def add_services(asset, services, digest, routes):
    """Keep additional reviewed bindings separate from the portable search contract."""
    require(services.get("versionCode") == asset["versionCode"] and
            services.get("apkSha256") == asset["apkSha256"], "services describe another installation")
    combined = dict(asset)
    for kind in ("classes", "methods", "fields"):
        extra = services[kind]
        require(isinstance(extra, dict) and extra and not extra.keys() & asset[kind].keys()
                and all(isinstance(v, str) and re.fullmatch(r"[a-zA-Z$][\w$]*", v) for v in extra.values()),
                f"invalid or overlapping service {kind}")
        combined[kind] = {**asset[kind], **extra}
    classes = combined["classes"]
    require(len(classes) == len(set(classes.values())), "conflicting service types")
    preview, reroute = routes["previewEnvelope"], routes["reroute"]
    online = reroute["candidateCallbacks"]["online"]
    arm = services["routes"]["onlineRerouteArm"]
    require(type(arm) is int and arm == online["constructorArm"]
            and arm != reroute["candidateCallbacks"]["offline"]["constructorArm"]
            and online["method"].startswith("L" + classes["aylz"] + ";->"), "wrong online reroute callback")
    require(routes["request"] == "L" + classes["cqzl"] + ";"
            and routes["response"] == "L" + classes["cqzm"] + ";", "wrong directions messages")
    bindings = [
        (routes["send"], "caud#aq(xsi)", "(Lxsi;)Lazyb;"),
        (routes["callback"], "xsj#qX(azyn,java.lang.Object)", "(Lazyn;Ljava/lang/Object;)V"),
        (routes["requestField"], "xsi#a", ":Lcqzl;"),
        (preview["onlineSubscriber"], "wdt#D", ":Lxsh;"),
        (reroute["requestField"], "bmmc#r", ":Lcqzl;"),
    ]
    for actual, key, signature in bindings:
        require(actual == role_descriptor(key, signature, combined), f"directions path disagrees with {key}")
    require(routes["send"] == preview["dispatch"] == reroute["onlineDispatch"], "different route dispatches")
    combined["routes"] = {"onlineRerouteArm": arm, "pointOnMap": services["routes"]["pointOnMap"]}
    combined["evidenceSha256"] = {**asset["evidenceSha256"], "services": digest}
    return combined


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("profile", "relations", "observation"):
        parser.add_argument("--" + name, required=True, type=Path)
    parser.add_argument("--apks", nargs="+", type=Path, required=True,
                        help="the exact target APK set, as files or a directory")
    parser.add_argument("--services", type=Path, help="reviewed map and route bindings for this exact APK set")
    parser.add_argument("--output-dir", type=Path, default=ASSETS,
                        help="default: module's verified profile asset directory")
    args = parser.parse_args()
    profile, profile_hash = read_report(args.profile)
    relations, relations_hash = read_report(args.relations)
    observation, observation_hash = read_report(args.observation)
    asset = assemble(profile, relations, observation, {
        "profile": profile_hash, "relations": relations_hash, "observation": observation_hash,
    }, json.loads((HERE / "contract.json").read_text()))
    paths = apk_paths(args.apks)
    if args.services:
        from resources import resource_names
        from route_transport import locate
        services, digest = read_report(args.services)
        require(resource_names(paths).get(services["routes"]["pointOnMap"]) == "string/DA_POINT_ON_MAP",
                "wrong point-on-map label")
        base, = [p for p in paths if p.name == "base.apk"]
        asset = add_services(asset, services, digest, locate(base, True, True, True))
    bind_install_identities(asset, read_install_identities(paths))
    target = args.output_dir / f"{asset['versionCode']}.json"
    target.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile("w", dir=target.parent, delete=False) as out:
        json.dump(asset, out, sort_keys=True, indent=2)
        out.write("\n")
    Path(out.name).replace(target)
    print(target)


if __name__ == "__main__":
    try:
        main()
    except (KeyError, TypeError, ValueError, OSError, subprocess.SubprocessError) as error:
        sys.exit(f"Could not package Maps profile: {error}")
