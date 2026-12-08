"""Observe Maps search UI during the five controlled public-keyword trials.

The accessibility tree stays in memory. Only pass after()'s aggregate return
value to a report. Nothing is written to the device to collect the tree.
"""
import re
import subprocess
import sys
import time
import unicodedata
import xml.etree.ElementTree as ET

MAPS = "com.google.android.apps.maps"
QUERY = "广州塔"
PLACE_NAMES = (QUERY, "广州塔摩天轮", "广州塔码头", "广州塔景区", "广州塔站", "Canton Tower")
EDITOR = "search_omnibox_edit_text"
HOME = "search_omnibox_text_box"
SUGGEST = "typed_suggest_container"
RESULTS = "search_list_layout"
CARD = "business_place_card"
EMPTY = {"", "Search here", "在此搜索", "搜索此处", "搜索地点"}
PHASES = ("pause", "keyboard", "recent", "fill", "place")
BRAND_TITLE_KINDS = {"Starbucks": 1, "Starbucks Coffee": 2, "星巴克": 3, "星巴克咖啡": 4}


class ProbeUIError(RuntimeError):
    pass


def unique(items):
    items = list(items)
    return items[0] if len(items) == 1 else None


def rid(n):
    return n.get("resource-id", "").rsplit("/", 1)[-1]


def text(n):
    return n.get("text", "") if n is not None else ""


def nodes(root):
    if root is None:
        return []
    return [n for n in root.iter("node") if n.get("package") == MAPS
            and n.get("visible-to-user") != "false"]


def view(root, name):
    return unique(n for n in nodes(root) if rid(n) == name)


def labels(root):
    return [n for n in nodes(root) if n.get("class") == "android.widget.TextView" and text(n)]


def bounds(n):
    m = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds", ""))
    if m is None:
        raise ProbeUIError("控件边界不可用")
    x1, y1, x2, y2 = map(int, m.groups())
    if x1 >= x2 or y1 >= y2:
        raise ProbeUIError("控件不可见")
    return x1, y1, x2, y2


def center(n):
    x1, y1, x2, y2 = bounds(n)
    return str((x1 + x2) // 2), str((y1 + y2) // 2)


def public_name(value, query):
    if query == QUERY:
        return (value in PLACE_NAMES or re.fullmatch(r"广州塔[\w·（）() -]{1,48}", value) is not None)
    return (re.fullmatch(r"(?:星巴克(?:咖啡)?|Starbucks)(?:[（(· -][\w（）()· -]{1,60})?", value, re.I)
            is not None)


def recent_target(root, query=QUERY):
    editor = view(root, EDITOR)
    if text(editor) not in EMPTY or any(view(root, name) is not None
                                        for name in (SUGGEST, CARD, RESULTS)):
        return None
    # Match the label inside the recent-search section. The runtime observer
    # independently checks that this click dispatched a text-history request.
    parents = {child: p for p in root.iter() for child in p}
    wanted = unique(n for n in labels(root) if text(n) == query)
    p = parents.get(wanted)
    while p is not None and p.tag == "node":
        if view(p, EDITOR) is not None:
            break
        if rid(p) in ("recent_searches", "recent_search_list") or any(
                text(n).casefold() in {"最近搜索", "近期搜索", "recent searches", "recent"}
                for n in labels(p)):
            return wanted
        p = parents.get(p)
    return None


def suggestion_target(root, phase, query=QUERY):
    container = view(root, SUGGEST)
    descendants = nodes(container)
    parents = {child: p for p in descendants for child in p}
    candidates = labels(container)
    if phase == "place" and query == "星巴克" and any(
            n.get("content-desc", "").startswith("Activate to enter suggestion ") for n in descendants):
        # The English card header can use the English brand with a second
        # localized name underneath. Prefer an explicitly labeled English row
        # in this locale so the same exact-title control can be run.
        candidates.sort(key=lambda n: (not distinctive_store(text(n)),
                                       not selected_addresses(root, n),
                                       not text(n).casefold().startswith("starbucks")))
    for label in candidates:
        name = text(label)
        if not public_name(name, query) or (phase == "fill" and name == query):
            continue
        row = parents.get(label)
        while row is not None and row is not container:
            row_labels = labels(row)
            if sum(public_name(text(n), query) for n in row_labels) != 1:
                break
            if phase == "fill":
                commands = {"填入搜索框", "填入搜索字词", "fill search box", "fill in search box",
                            "refine search", f"activate to enter suggestion {name} into search bar".casefold()}
                arrow = unique(n for n in nodes(row) if n.get("clickable") == "true"
                               and (rid(n) == "edit_query" or n.get("content-desc", "").casefold() in commands))
                if arrow is not None:
                    return arrow, name
            elif row.get("clickable") == "true":
                subtitles = [text(n) for n in row_labels if n is not label]
                distance = any(re.fullmatch(r"[\d,.]+\s*(?:km|m|mi|公里|千米|米|英里)", s, re.I)
                               for s in subtitles)
                address = any(s.startswith(("广州市", "广东省广州市")) for s in subtitles)
                mapped_place = distance and any(re.search(r"\b(?:China|Guangdong|Guangzhou)\b|广东|广州", s, re.I)
                                                for s in subtitles)
                directions = any(n.get("content-desc", "").casefold() in {"directions", "路线"} for n in nodes(row))
                if address or mapped_place or directions:
                    return label, name
            row = parents.get(row)
    return None, None


def distinctive_store(title):
    if not public_name(title, "星巴克"):
        return False
    if re.fullmatch(r"(?:星巴克(?:咖啡)?|starbucks(?: coffee)?)(?:店)?", title.strip(), re.I):
        return False
    return bool(re.search(r"[（(].{2,}[)）]|(?:starbucks(?: coffee)?|星巴克)\s*[-·]\s*\S.{1,}", title, re.I))


def normalized_address(value):
    exact = re.sub(r"^(?:address\s*[:：]\s*|地址\s*[:：]\s*)", "", value.strip(), flags=re.I)
    value = unicodedata.normalize("NFKC", exact).casefold()
    # A city, a distance or street-only label can be common to several stores.
    street = re.sub(r"(?<!\d)\d{5,6}(?!\d)", "", value)  # A postal code alone is insufficient.
    if "..." in value or not re.search(r"\d", street) or not re.search(
            r"\b(?:road|rd|street|st|ave|avenue|lane|ln|plaza|building|floor|mall)\b|路|街|巷|号|广场|大厦", value):
        return ""
    return exact


def selected_addresses(root, label):
    if label is None:
        return set()
    container = view(root, SUGGEST)
    parents = {child: p for p in nodes(container) for child in p}
    row = parents.get(label)
    while row is not None and row is not container:
        if row.get("clickable") == "true":
            return {address for n in labels(row) if n is not label
                    and (address := normalized_address(text(n)))}
        row = parents.get(row)
    return set()


def anonymous_card_title(card):
    # 26.46 renders an unlabeled header block followed by an actions pane.
    # Identify that layout before evaluating the text, including a coordinate
    # title when present. A matching address or review lower down cannot qualify.
    if card is None or len(card) < 2:
        return None
    header, controls = card[0], card[1]
    actions = {"directions", "start", "路线", "开始导航", "导航"}
    if not any(n.get(k, "").casefold() in actions
               for n in nodes(controls) for k in ("text", "content-desc")):
        return None
    rows = labels(header)
    if not rows:
        return None
    boxes = []
    for n in rows:
        m = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds", ""))
        if m is None:
            return None
        boxes.append(tuple(map(int, m.groups())))
    x, y, right, bottom = boxes[0]
    if right <= x or bottom <= y or any(b[1] < bottom for b in boxes[1:]):
        return None
    return rows[0]


def outcome_messages(root, query, box_matches):
    labels_seen = {n.get(k, "").strip().casefold().replace("’", "'")
                   for n in nodes(root) for k in ("text", "content-desc")}
    quoted = {f"no results for {query}", f'no results for "{query}"', f"no results for “{query}”",
              f"找不到与“{query}”匹配的结果"}
    empty = bool(labels_seen & quoted) or (box_matches and bool(labels_seen & {
        "no results found", "no places found", "no results found on google maps", "no results",
        "no results for this area", "no results found. try panning or zooming the map.",
        "未找到任何结果", "未找到任何地点", "没有搜索结果", "未找到相关结果"}))
    error = (view(root, "result_list_error_layout") is not None or
             any(re.match(r"(?:can't connect\b|unable to connect\b|couldn't connect\b|"
                          r"(?:please )?check your (?:network |internet )?connection\b|"
                          r"(?:maps is|you(?: are|'re)) offline\b|无法连接|请检查您的网络连接|网络连接状况不佳)", s)
                 for s in labels_seen))
    return empty, error


def result_list(root, query):
    listing = view(root, RESULTS)
    if listing is not None:
        return listing
    # Some layouts attach the results header and recycler as siblings. Only
    # associate that separate recycler when it holds an actual public result
    # title and no editing/suggestion/place sheet is covering it.
    if (view(root, "search_results_header") is None or view(root, SUGGEST) is not None
            or view(root, CARD) is not None):
        return None
    return unique(n for n in nodes(root) if n.get("class", "").endswith("RecyclerView")
                  and any(rid(label) in {"title", "place_title"} and public_name(text(label), query)
                          for label in labels(n)))


def submitted_surface(root, query):
    # Additional evidence from the same UI snapshot as the phase result. A
    # separate UIAutomator process can displace the runner's accessibility
    # connection. Never export UI text, full resource paths or the hierarchy.
    observed = {"result_list_error_layout", "result_list_loading", "search_list_layout",
                "search_results_header", "no_results_header", "no_results_body",
                "retry_loading_button", "place_page_view", "business_place_card",
                "search_omnibox_text_box", "search_omnibox_edit_text", "typed_suggest_container"}
    tree = nodes(root)
    return {"resources": sorted(observed & {rid(n) for n in tree}),
            "visibleRecyclers": sum(n.get("class", "").endswith("RecyclerView") for n in tree),
            "publicResultTitleNodes": sum(rid(n) in {"title", "place_title"} and public_name(text(n), query)
                                          for n in tree),
            "visibleMapsNodes": len(tree)}


def summary(phase, root, selected, query=QUERY, addresses=()):
    """Only count a card title inside its header. Exclude the omnibox and other card text."""
    container, listing, card = view(root, SUGGEST), result_list(root, query), view(root, CARD)
    editor = view(root, EDITOR)
    editor_value = text(editor)
    card_labels = labels(card)
    title_nodes = [n for n in card_labels
                   if rid(n) in {"header_place_title", "place_details_title", "place_title"}]
    heading = unique(title_nodes)
    if not title_nodes and card_labels and card_labels[0].get("heading") == "true":
        heading = card_labels[0]
    if not title_nodes and heading is None:
        heading = anonymous_card_title(card)
    result_titles = [n for n in labels(listing) if rid(n) in {"title", "place_title"}]
    rows = sum(public_name(text(n), query) for n in labels(container))
    card_matches = heading is not None and text(heading) == selected
    result_matches = any(public_name(text(n), query) for n in result_titles)
    editor_matches = editor is not None and editor_value == selected
    box = view(root, HOME)
    search_box_matches = editor_matches or (box is not None and
                          any(text(n) == selected for n in nodes(box)))
    empty_message, error = outcome_messages(root, query, search_box_matches)
    loading = (view(root, "result_list_loading") is not None
               or view(root, "search_omnibox_loading_spinner") is not None
               or any(n.get("class", "").endswith("ProgressBar") for n in nodes(listing)))
    settled = (card is None and container is None and (editor is None or editor.get("focused") != "true")
               and not loading and not error)
    result_surface = listing is not None and search_box_matches and settled
    empty = (empty_message and not error and card is None and container is None and not result_titles
             and settled)
    selected_en = selected.casefold().startswith("starbucks")
    selected_zh = selected.startswith("星巴克")
    main_title = text(heading)
    secondary = card_labels[1] if len(card_labels) > 1 and card_labels[0] is heading else None
    card_addresses = set()
    if card is not None and addresses:
        # The address action may sit below the summary card in the same place
        # sheet. Accept an address from that sheet only with a semantic label.
        candidates = nodes(card)
        sheet = view(root, "place_nested_scroll_view")
        if sheet is not None and card in nodes(sheet):
            candidates.extend(n for n in nodes(sheet)
                              if rid(n) in {"address", "street_address", "place_address"}
                              or n.get("content-desc", "").casefold().startswith(("address:", "地址：")))
        card_addresses = {addr for n in candidates for attr in ("content-desc", "text")
                          if (addr := normalized_address(n.get(attr, "")))}
    address_match = not card_addresses.isdisjoint(addresses)
    secondary_matches = secondary is not None and text(secondary) == selected
    localized_store = (main_title.casefold() in {"starbucks", "starbucks coffee"} and selected_zh
                       and secondary_matches and address_match)
    identity_confirmed = card_matches if query != "星巴克" else (
        (card_matches and (distinctive_store(selected) or address_match)) or localized_store)
    if phase == "pause":
        passed = rows > 0 and editor_value == query and card is None and listing is None
    elif phase == "fill":
        passed = (editor_matches and selected != query and editor.get("focused") == "true"
                  and card is None and listing is None)
    elif phase == "place":
        passed = identity_confirmed
    else:
        passed = not loading and not error and (
            empty or result_surface or (heading is not None and public_name(main_title, query)))
    return {"passed": passed, "suggestionsWithPublicName": rows,
            "visibleResultTitles": len(result_titles), "matchingResultTitle": result_matches,
            "cardVisible": card is not None, "cardTitleIdentified": heading is not None,
            "cardTitleMatchesSelection": card_matches, "editorVisible": editor is not None,
            "editorMatchesSelection": editor_matches, "searchBoxMatchesSelection": search_box_matches,
            "emptySearchResults": empty, "resultListVisible": listing is not None, "networkError": error,
            "resultSurfaceConfirmed": result_surface, "resultLoading": loading,
            "selectedBrandEnglish": selected_en, "selectedBrandChinese": selected_zh,
            "cardBrandTitleKind": BRAND_TITLE_KINDS.get(main_title, 0),
            "cardBrandEnglish": main_title.casefold().startswith("starbucks"),
            "cardBrandChinese": main_title.startswith("星巴克"),
            "cardSecondaryMatchesSelection": secondary_matches, "nativePlaceIdentityConfirmed": identity_confirmed,
            "selectedBranchTitle": distinctive_store(selected), "selectedAddressAvailable": bool(addresses),
            "cardAddressVisible": bool(card_addresses), "cardAddressMatchesSelection": address_match}


def confirm_feature_identity(ui, trace):
    """One click and one unambiguous feature across every observed header render."""
    kind = ui.get("cardBrandTitleKind")
    checked = trace.get("checkedPlaceFeature")
    return (ui.get("cardVisible") is True and ui.get("cardTitleIdentified") is True
            and ui.get("networkError") is False and ui.get("samePlaceSheetAfterSwipe", True) is True
            and (ui.get("selectedBrandEnglish") is True or ui.get("selectedBrandChinese") is True)
            and type(kind) is int and kind in BRAND_TITLE_KINDS.values()
            and trace.get("faults") == 0 and trace.get("suggestionClicks") == 1
            and trace.get("clickedPlaceFeature") == 1 and type(checked) is int and checked > 0
            and trace.get("samePlaceFeature") == checked and trace.get("placeHeaderKind") == kind)


def sheet_context(root):
    sheet, card = view(root, "place_nested_scroll_view"), view(root, CARD)
    if sheet is None or card is None or card not in nodes(sheet) or not len(card):
        return ()
    # In-memory continuity check for one vertical gesture. Include a detail
    # other than either language of the common brand. Nothing here is logged.
    signature = tuple(text(n) for n in labels(card[0])[:4])
    if len(signature) >= 3 and any(not public_name(v, "星巴克") for v in signature):
        return signature
    return ()


def sheet_swipe(root):
    card = view(root, CARD)
    if not sheet_context(root):
        return None
    try:
        left, top, right, bottom = bounds(card[0])
        screen_left, screen_top, screen_right, screen_bottom = bounds(nodes(root)[0])
    except ProbeUIError:
        return None
    screen_height = screen_bottom - screen_top
    # Start inside the visible header, above its action buttons. A card already
    # near the top doesn't have enough room for an expansion gesture.
    x = (left + right) // 2
    start = top + (bottom - top) // 6
    end = max(screen_top + screen_height // 8, start - screen_height // 2)
    if not (screen_left < x < screen_right and screen_top < end < start < screen_bottom
            and top > screen_top + screen_height // 4):
        return None
    return tuple(map(str, (x, start, x, end)))


class DeviceUI:
    def __init__(self, serial, *, interactive=False, query=QUERY):
        if query not in (QUERY, "星巴克"):
            raise ValueError("Unknown public test keyword")
        self.query = query
        self.pinyin = "guangzhouta" if query == QUERY else "xingbake"
        self.submit_landmark = None
        if not serial:
            raise ValueError("Specify an ADB serial")
        self.adb = ["adb", "-s", serial]
        self.interactive = interactive
        self.type_landmark = None
        self.selected = self.query
        self.addresses = set()

    def _adb(self, *args):
        try:
            return subprocess.run([*self.adb, *args], capture_output=True,
                                  timeout=25, check=True).stdout
        except (OSError, subprocess.SubprocessError):
            raise ProbeUIError("ADB 未能完成界面操作") from None

    def _screen(self):
        # During cold startup the accessibility service can report no idle window.
        for attempt in range(3):
            data = self._adb("exec-out", "uiautomator", "dump", "/dev/tty")
            begin = data.find(b"<hierarchy")
            end = data.find(b"</hierarchy>", begin)
            if begin >= 0 and end > begin:
                break
            if attempt < 2:
                time.sleep(.4)
        else:
            raise ProbeUIError("设备未返回界面层级")
        try:
            root = ET.fromstring(data[begin:end + len(b"</hierarchy>")])
        except ET.ParseError:
            raise ProbeUIError("设备返回的界面层级不完整") from None
        if not nodes(root):
            raise ProbeUIError("请先在前台打开 Maps")
        return root

    def _tap(self, n):
        self._adb("shell", "input", "tap", *center(n))

    def _ask(self, instruction):
        if not self.interactive or not sys.stdin.isatty():
            raise ProbeUIError("未能自动识别试验控件")
        input(instruction + "。操作完成后按回车。")

    def _empty_editor(self):
        for _ in range(5):
            root = self._screen()
            ed = view(root, EDITOR)
            if ed is not None and ed.get("focused") == "true" and text(ed) in EMPTY:
                return
            home = view(root, HOME)
            if text(ed) in EMPTY and home is not None and home.get("clickable") == "true" and all(
                    view(root, name) is None for name in (RESULTS, CARD, SUGGEST)):
                self._tap(home)
            elif ed is not None and ed.get("focused") == "true" and text(ed).strip().lower() == self.pinyin:
                clear = view(root, "search_omnibox_text_clear")
                if clear is None: break
                self._tap(clear)
            elif (view(root, RESULTS) is not None or view(root, CARD) is not None
                  or (ed is not None and public_name(text(ed), self.query))):
                self._adb("shell", "input", "keyevent", "KEYCODE_BACK")
            else:
                break
        self._ask("请在 Maps 首页打开空白搜索框")
        self._require_editor(self._screen(), EMPTY)

    @staticmethod
    def _require_editor(root, allowed):
        editor = view(root, EDITOR)
        if editor is None or editor.get("focused") != "true" or text(editor) not in allowed:
            raise ProbeUIError("未确认 Maps 的输入框和本次公开测试词")

    def _type(self):
        self._require_editor(self._screen(), EMPTY)
        if self.type_landmark:
            self.type_landmark()
        else:
            self._adb("shell", "input", "text", self.pinyin)
            self._adb("shell", "input", "keyevent", "KEYCODE_SPACE")
        if text(view(self._screen(), EDITOR)) != self.query:
            self._ask(f"请使用当前输入法将搜索框改为「{self.query}」，并停在编辑页")
        self._require_editor(self._screen(), {self.query})

    def prepare(self, phase):
        if phase not in PHASES:
            raise ValueError("Unknown UI phase")
        self.selected = self.query
        self.addresses.clear()
        if phase == "recent" and recent_target(self._screen(), self.query) is not None:
            return
        self._empty_editor()
        if phase in ("keyboard", "fill", "place"):
            self._type()

    def before(self, phase):
        root = self._screen()
        self._require_phase(root, phase)
        if result_list(root, self.query) is not None or view(root, CARD) is not None:
            raise ProbeUIError("提交前已显示结果或地点卡")
        if phase == "pause" and view(root, SUGGEST) is not None:
            raise ProbeUIError("输入前已显示文字联想")
        if phase in ("place", "fill"):
            if view(root, SUGGEST) is None:
                raise ProbeUIError("未显示原生联想列表")
            node, selected = suggestion_target(root, phase, self.query)
            if phase == "place":
                self.addresses = selected_addresses(root, node)
            if selected is None:
                allowed = [text(n) for n in labels(view(root, SUGGEST))]
                selected = next((n for n in allowed if public_name(n, self.query)
                                 and (phase == "place" or n != self.query)), None)
            if selected is None:
                raise ProbeUIError("联想列表里没有可核验的公开地标选项")
            self.selected = selected
        return (phase, self.selected)

    def _require_phase(self, root, phase):
        if phase == "recent" and recent_target(root, self.query) is not None:
            return
        self._require_editor(root, EMPTY if phase in ("pause", "recent") else {self.query})

    def act(self, phase):
        root = self._screen()
        self._require_phase(root, phase)
        if phase == "pause":
            self._type()
        elif phase == "keyboard":
            if self.submit_landmark:
                self.submit_landmark()
            else:
                self._adb("shell", "input", "keyevent", "KEYCODE_ENTER")
        elif phase == "recent":
            target = recent_target(root, self.query)
            if target is None:
                self._ask(f"请点最近搜索中的文字查询「{self.query}」")
            else:
                self._tap(target)
        elif phase in ("fill", "place"):
            node, selected = suggestion_target(root, phase, self.query)
            if node is not None and selected == self.selected:
                if phase == "place" and self.addresses != selected_addresses(root, node):
                    raise ProbeUIError("点选前地点行已更新")
                self._tap(node)
            elif phase == "fill":
                self._ask(f"请点「{self.selected}」旁的填词箭头")
            else:
                self._ask(f"请点具体地点联想「{self.selected}」")
        else:
            raise ValueError("Unknown UI phase")

    def after(self, phase, before):
        if before != (phase, self.selected):
            raise ProbeUIError("操作与开始观察时的页面不一致")
        deadline = time.monotonic() + 12
        original = None
        signature = ()
        while True:
            root = self._screen()
            evidence = summary(phase, root, self.selected, self.query, self.addresses)
            if phase in ("keyboard", "recent"):
                evidence["searchSurface"] = submitted_surface(root, self.query)
            if original is not None:
                continuous = sheet_context(root) == signature
                evidence["placeSheetExpanded"] = True
                evidence["samePlaceSheetAfterSwipe"] = continuous
                if continuous:
                    evidence["initialCardTitleMatchesSelection"] = original["cardTitleMatchesSelection"]
                    evidence["initialSearchBoxMatchesSelection"] = original["searchBoxMatchesSelection"]
                else:
                    evidence["passed"] = evidence["nativePlaceIdentityConfirmed"] = False
            elif (phase == "place" and self.query == "星巴克" and self.addresses and not evidence["passed"]
                  and not evidence["cardAddressVisible"] and not evidence["selectedBranchTitle"]
                  and (evidence["cardTitleMatchesSelection"] or evidence["cardSecondaryMatchesSelection"])):
                gesture = sheet_swipe(root)
                if gesture:
                    signature = sheet_context(root)
                    original = evidence
                    self._adb("shell", "input", "swipe", *gesture, "450")
                    deadline = time.monotonic() + 8
                    continue
            if evidence["passed"] or time.monotonic() >= deadline:
                return evidence
            time.sleep(.3)
