#!/usr/bin/env python3
"""Inspect the current transit page, or exercise a public Guangzhou route through Maps' mode tabs."""
import argparse
import json
import re
import shlex
import subprocess
import time
import xml.etree.ElementTree as ET

PACKAGE = "com.google.android.apps.maps"
TAG = "MapsBridgeRoute"
# Start reversed: the native swap control then requests Canton Tower -> Tianhe Sports Center.
LINK = ("https://www.google.com/maps/dir/?api=1&origin=23.1406,113.3199"
        "&destination=23.1085,113.3190&travelmode=driving")
LABELS = {"swap": r"swap|reverse|交换|互换|調換|对调",
          "driving": r"driv|驾车|开车|駕車|開車",
          "transit": r"transit|public transport|公交|公共交通|大眾運輸",
          "walking": r"walk|步行"}
MEASURE = re.compile(r"\d+(?:[.,]\d+)?\s*(?:分钟|分鐘|小时|小時|公里|千米|英里|"
                     r"(?:hours?|hrs?|minutes?|mins?|km|mi|h|m)\b|米)", re.I)
DURATION = re.compile(r"(\d+(?:[.,]\d+)?)\s*(?:分钟|分鐘|小时|小時|"
                      r"(?:hours?|hrs?|minutes?|mins?|h)\b)", re.I)
PUBLIC_LINE = re.compile(r"(?:地[铁鐵])?\d{1,2}[号號][线線]|APM[线線]|"
                         r"\bline \d{1,2}\b|(?:旅游公交|高峰快线|夜班|夜)?\d{1,3}路", re.I)
DETAIL_IDS = {"trip_details_summary_header", "consistent_trip_card_eta_summary", "trip_details_contents"}
EVENT = re.compile(r"MapsBridgeRoute:\s*(provider-(?:request|response)-\[[A-Z, ]+\]|"
                   r"unsupported-request|projection-unavailable|provider-unavailable|transport-pass)$")


def rid(node):
    return node.get("resource-id", "").split("/")[-1]


def labels(node):
    return " ".join(node.get(k, "") for k in ("content-desc", "text"))


def transit_page(root):
    """Classify visible rows. Keep station names, labels and measurements out of --current output."""
    nodes = list(root.iter("node"))
    tabs = next((n for n in nodes if rid(n) == "directions_mode_tabs" and n.get("package") == PACKAGE), None)
    observation = {"state": "not_route_preview", "rows": 0, "blank": None}
    if tabs is None:
        return observation, []
    if not any(n.get("selected") == "true" and re.search(LABELS["transit"], labels(n), re.I)
               for n in tabs.iter("node")):
        observation["state"] = "transit_not_selected"
        return observation, []
    ids = {rid(n) for n in nodes if n.get("package") == PACKAGE}
    if "result_list_error_layout" in ids:
        observation.update(state="error", blank=True)
        return observation, []
    if {"result_list_loading", "trip_details_loading_contents"} & ids:
        observation["state"] = "loading"
        return observation, []
    lists = [n for n in nodes if rid(n) == "directions_group_list" and n.get("package") == PACKAGE]
    if not lists:
        observation["state"] = "list_not_visible"
        return observation, []
    cards = []
    for listing in lists:
        parents = {child: parent for parent in listing.iter() for child in parent}
        for eta in listing.iter("node"):
            if rid(eta) != "consistent_trip_card_eta_summary":
                continue
            # Rows expose their ETA and line labels in sibling subviews. Stop at the
            # clickable card or the list's direct child; never borrow a sibling row's route.
            row = eta
            while parents[row] is not listing and row.get("clickable") != "true":
                row = parents[row]
            if sum(rid(n) == "consistent_trip_card_eta_summary" for n in row.iter("node")) != 1:
                row = eta
            card_text = " ".join(labels(n) for n in row.iter("node"))
            durations = [m.group() for m in DURATION.finditer(card_text) if float(m[1].replace(",", ".")) > 0]
            cards.append((durations, PUBLIC_LINE.findall(card_text)))
    observation.update(state="results" if cards else "no_visible_cards", rows=len(cards), blank=not cards)
    return observation, cards


class Device:
    def __init__(self, serial):
        self.adb = ["adb", "-s", serial]

    def shell(self, *args):
        return subprocess.check_output([*self.adb, "shell", shlex.join(args)],
                                       timeout=30, text=True).strip()

    def ui(self, require_preview=True):
        data = subprocess.check_output([*self.adb, "exec-out", "uiautomator", "dump", "/dev/tty"], timeout=20)
        # Keep the tree in memory. Never print account information, endpoint names, or user history.
        end = b"</hierarchy>"
        xml = ET.fromstring(data[data.index(b"<?xml"):data.index(end) + len(end)])
        if require_preview and not any(n.get("package") == PACKAGE and rid(n) == "directions_mode_tabs"
                                       for n in xml.iter("node")):
            raise ValueError("Maps route preview is not visible")
        return xml

    def button(self, root, action):
        scope = root if action == "swap" else next(n for n in root.iter("node") if rid(n) == "directions_mode_tabs")
        for node in scope.iter("node"):
            label = " ".join(node.get(k, "") for k in ("content-desc", "text"))
            if re.search(LABELS[action], label, re.I):
                return node
        raise ValueError(f"Missing {action} control in the route preview")

    def click(self, action):
        self.tap(self.button(self.ui(), action))

    def tap(self, node):
        x0, y0, x1, y1 = map(int, re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.get("bounds")).groups())
        self.shell("input", "tap", str((x0 + x1) // 2), str((y0 + y1) // 2))

    def sample(self, since, action):
        root = self.ui()
        controls = list(root.iter("node"))
        found, durations = set(), []
        transit = None
        transit_lines = set()
        if action == "transit":
            transit, cards = transit_page(root)
            # The fixed-route check requires a recognizable line and a duration in
            # one card. In particular, a timed tab over an empty list cannot pass.
            for times, lines in cards:
                if times and lines:
                    transit_lines.update(lines)
                    for value in times:
                        if value not in found:
                            found.add(value)
                            durations.append(value)
        tab_measures = []
        if action != "swap":
            tab = self.button(root, action)
            tab_measures = MEASURE.findall(tab.get("content-desc", ""))
        for node in controls:
            if action == "transit" or rid(node) not in DETAIL_IDS:
                continue
            for desc in node.iter("node"):
                for key in ("text", "content-desc"):
                    for m in MEASURE.finditer(desc.get(key, "")):
                        value = m.group().strip()
                        if value not in found:
                            found.add(value)
                            durations.append(value)
        log = subprocess.check_output([*self.adb, "logcat", "-d", "-T", since, "-s", TAG + ":D", "*:S"],
                                      text=True, timeout=20)
        return {"tabSelected": None if action == "swap" else self.button(root, action).get("selected") == "true",
                "transitPage": transit,
                "visibleRouteMeasures": durations[:20],
                "selectedTabMeasures": tab_measures,
                "publicTransitLines": sorted(transit_lines) if action == "transit" else None,
                "visibleDetailViews": sorted({rid(n) for n in controls if rid(n) in DETAIL_IDS
                                              or rid(n) in {"trip_details_loading_contents", "result_list_error_layout"}}),
                "transportEvents": [match[1] for line in log.splitlines() if (match := EVENT.search(line))]}


def completed(sample):
    if sample.get("tabSelected") is False or not sample.get("visibleRouteMeasures"):
        return False
    views = set(sample["visibleDetailViews"])
    if not views or views & {"result_list_error_layout", "trip_details_loading_contents"}:
        return False
    transit = sample["transitPage"]
    return transit is None or (transit["state"] == "results" and bool(sample["publicTransitLines"]))


def detail_sections(root):
    ids = {rid(n) for n in root.iter("node") if n.get("package") == PACKAGE}
    return {"details": "trip_details_contents" in ids and "details_cardlist" in ids,
            "ride": "transit_trip_details_departure_content" in ids,
            "access": "details_non_transit_leg" in ids,
            "error": "result_list_error_layout" in ids}


def verify_card(device):
    root = device.ui()
    state, _ = transit_page(root)
    if state["state"] != "results":
        raise ValueError("A visible transit itinerary is required")
    listing = next(n for n in root.iter("node") if rid(n) == "directions_group_list")
    parents = {child: parent for parent in listing.iter() for child in parent}
    row = next(n for n in listing.iter("node") if rid(n) == "consistent_trip_card_eta_summary")
    while row is not listing and row.get("clickable") != "true":
        row = parents[row]
    if row is listing:
        raise ValueError("No selectable itinerary")
    pid = device.shell("pidof", PACKAGE)
    device.tap(row)
    deadline = time.monotonic() + 12
    while True:
        if not pid or pid != device.shell("pidof", PACKAGE):
            raise ValueError("Maps restarted while opening the itinerary")
        root = device.ui(require_preview=False)
        sections = detail_sections(root)
        if sections["details"] and sections["ride"] or time.monotonic() >= deadline:
            break
        time.sleep(.4)
    # Never send Back to a system dialog or another application after a crash.
    if sections["details"] and pid == device.shell("pidof", PACKAGE):
        device.shell("input", "keyevent", "KEYCODE_BACK")
        deadline = time.monotonic() + 8
        while time.monotonic() < deadline:
            state, _ = transit_page(device.ui(require_preview=False))
            if state["state"] == "results":
                break
    else:
        state = {"state": "details_missing"}
    return {**sections, "backToList": state["state"] == "results"}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--current", action="store_true", help="inspect the current transit page without interacting with it")
    mode.add_argument("--open-card", action="store_true", help="open the first visible transit itinerary and return to the list")
    args = parser.parse_args()
    device = Device(args.serial)
    if args.current:
        observation, _ = transit_page(device.ui(require_preview=False))
        print(json.dumps(observation))
        return
    if args.open_card:
        result = verify_card(device)
        print(json.dumps(result))
        if result["error"] or not (result["ride"] and result["backToList"]):
            raise SystemExit("The transit itinerary did not open and return successfully")
        return
    info = device.shell("dumpsys", "package", PACKAGE)
    version = int(re.search(r"^\s*versionCode=(\d+)", info, re.M)[1])
    original = device.shell("getprop", "log.tag." + TAG)
    report = {"versionCode": version, "fixture": "Guangzhou public endpoints", "actions": {}}
    try:
        device.shell("setprop", "log.tag." + TAG, "D")
        device.shell("am", "start", "-W", "-a", "android.intent.action.VIEW", "-d", LINK, "-p", PACKAGE)
        time.sleep(6)
        for action in ("swap", "transit", "walking", "driving"):
            since = device.shell("date", "+%s.%3N")
            try:
                device.click(action)
                deadline = time.monotonic() + 24
                while True:
                    time.sleep(2)
                    sample = device.sample(since, action)
                    if (completed(sample)
                            and (action != "swap" or any(e.startswith("provider-response-") for e in sample["transportEvents"]))):
                        break
                    if time.monotonic() >= deadline:
                        break
                report["actions"][action] = sample
            except ValueError:
                report["actions"][action] = {"error": "Route preview or mode control disappeared"}
                break
    finally:
        device.shell("setprop", "log.tag." + TAG, original)
    phases = list(report["actions"].values())
    report["passed"] = (len(phases) == 4 and all("error" not in phase for phase in phases)
                        and any(event.startswith("provider-response-") for event in phases[0]["transportEvents"])
                        and all(completed(phase) for phase in phases)
                        and not any(event in ("unsupported-request", "provider-unavailable", "projection-unavailable", "transport-pass")
                                    for phase in phases for event in phase["transportEvents"]))
    print(json.dumps(report, indent=2, ensure_ascii=False))
    if not report["passed"]:
        raise SystemExit("The preview check did not observe all three completed route cards")


if __name__ == "__main__":
    main()
