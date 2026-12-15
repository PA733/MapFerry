#!/usr/bin/env python3
"""Build the Guangzhou driving trial APK. Enable log.tag.MapsBridgeNavTrial=D when testing."""
import argparse
import importlib.util
from pathlib import Path
import shutil
import tempfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]


def replace_once(path, old, new):
    source = path.read_text()
    if source.count(old) != 1:
        raise ValueError(f"Trial source anchor changed in {path.name}: {old}")
    path.write_text(source.replace(old, new))


def install_named_observation(hooks, transport):
    for name in ("NamedObservation.java", "NamedRequestObservation.java"):
        shutil.copyfile(HERE / name, hooks / name)
    area = hooks / "NavigationTrialArea.java"
    for method, params, guard in (
        ("startsAtPublicOrigin", "Coordinates origin, Coordinates destination", "NamedObservation.start(origin, destination)"),
        ("allowsReroute", "Coordinates fix, Coordinates destination", "NamedObservation.reroute(fix, destination)"),
    ):
        anchor = f"static boolean {method}({params}) {{"
        replace_once(area, anchor, anchor + f"\n        if ({guard}) return true;")
    request = hooks / "NativeRouteRequest.java"
    if "private static String waypointText(" in request.read_text():
        replace_once(request, "private static String waypointText(", "static String waypointText(")
    decision = "navigationModes = allowed;"
    replace_once(transport, decision, decision + "\n                NamedObservation.eligibility(request.origin, request.destination, delegate.navigationModes().contains(RoutePlan.Mode.DRIVING), navigationModes.contains(RoutePlan.Mode.DRIVING));")
    anchor = "try {\n                String existing = NativeRouteRequest.waypointTitle(request.destinationWaypoint);"
    replace_once(transport, anchor, "NamedRequestObservation.Capture nameCapture = NamedRequestObservation.capture(payload, request, ticket);\n            " + anchor)
    anchor = "Attempt job = new Attempt(call, epoch, previewEpoch, request, ticket);"
    replace_once(transport, anchor, anchor + "\n            job.nameCapture = nameCapture;\n"
                 "            if (nameCapture != null) job.restored = NamedRequestObservation.wire(request, nameCapture.expected());")
    anchor = "Set<RoutePlan.Mode> navigationModes = Collections.emptySet();\n"
    replace_once(transport, anchor, anchor + "        NamedRequestObservation.Capture nameCapture;\n        String restored;\n")
    anchor = 'trace("provider-request-" + request.modes);'
    replace_once(transport, anchor, "if (navigationModes.contains(RoutePlan.Mode.DRIVING)) NamedRequestObservation.publish(nameCapture, restored, request, ticket, aliasName);\n                " + anchor)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--reroute", action="store_true", help="also convert eligible online reroutes of the selected public test drive")
    parser.add_argument("--arrival-observe", action="store_true", help="record arrival state for the fixed public routes")
    parser.add_argument("--named-observe", action="store_true", help="trace destination name categories on the fixed public POI drives")
    parser.add_argument("--old-final-cue", action="store_true", help="replay the original final turn cue range for the arrival control")
    args = parser.parse_args()
    if args.named_observe:
        args.reroute = args.arrival_observe = True
    spec = importlib.util.spec_from_file_location("offline", ROOT / "scripts/build-offline.py")
    offline = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(offline)
    variant = "navRerouteTrial" if args.reroute else "navTrial"
    if args.named_observe:
        variant += "Named"
    if args.old_final_cue:
        if not args.arrival_observe:
            parser.error("--old-final-cue requires --arrival-observe")
        variant += "OldFinalCue"
    output = ROOT / "app/build/outputs/apk" / variant / "app-debug.apk"
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=output.parent) as work:
        stage = Path(work)
        offline.MAIN = Path(shutil.copytree(offline.MAIN, stage / "main"))
        hooks = offline.MAIN / "java/com/ypemc/mapferry/hook"
        if args.old_final_cue:
            replace_once(hooks / "NativeDriveGuidance.java", "if (maneuverIndex < plan.steps.size() - 1)",
                         "if (maneuverIndex < plan.steps.size())")
        for name in ("DrivingNavigationTrial.java", "NavigationTrialArea.java"):
            shutil.copyfile(HERE / name, hooks / name)
        response = hooks / "NativeRouteResponse.java"
        transport = hooks / "NativeRouteTransport.java"
        # Driving comparison builds only emit guidance for the public driving controls.
        # Once a matching trip reroutes, its new origin is checked by NavigationTrialArea.
        anchor = "allowed.retainAll(delegate.navigationModes());"
        replace_once(transport, anchor, anchor + """
                allowed.retainAll(Collections.singleton(RoutePlan.Mode.DRIVING));
                if (ticket == null && !DrivingNavigationTrial.enabled(request.origin, request.destination)) allowed.clear();""")
        marker = 'DrivingNavigationTrial.MARKER + (issued == null ? "" : "reroute/")' if args.arrival_observe else "DrivingNavigationTrial.MARKER"
        replace_once(response, "String id = queryId +", f'String id = (guided ? {marker} : "") + queryId +')
        entry = hooks / "MapsSearchEntry.java"
        install = "\n            DrivingNavigationTrial.install(this, routeSymbols);"
        if args.arrival_observe:
            shutil.copyfile(HERE / "ArrivalObservation.java", hooks / "ArrivalObservation.java")
            install += "\n            ArrivalObservation.install(this, routeSymbols);"
        if args.named_observe:
            install_named_observation(hooks, transport)
            install += "\n            NamedObservation.install(this, routeSymbols);"
        anchor = "NativeRouteTransport transport = NativeRouteTransport.install(hooks, routeSymbols, routeDelegate, waypoints);"
        replace_once(entry, anchor, anchor + install)
        area = "(origin, goal) -> RoutePlanner.isMainlandEndpoint(origin) && RoutePlanner.isMainlandEndpoint(goal)"
        if args.reroute:
            shutil.copyfile(HERE / "RerouteTrial.java", hooks / "RerouteTrial.java")
            shutil.copyfile(HERE / "RerouteObservation.java", hooks / "RerouteObservation.java")
            replace_once(entry, area, "NavigationTrialArea::allowsReroute")
            replace_once(entry, "transport.enableRerouting(owner);",
                         "RerouteObservation probe = RerouteObservation.install(routeHooks, routeSymbols, owner);\n"
                         "                    transport.enableRerouting(probe);\n"
                         "                    RerouteTrial.traceDispatch(this, routeSymbols, probe);")
        else:
            replace_once(entry, area, "(origin, goal) -> false")
        offline.build(stage, output)
    print(output)


if __name__ == "__main__":
    main()
