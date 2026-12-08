import unittest
import xml.etree.ElementTree as ET

from probe_ui import (CARD, EDITOR, MAPS, QUERY, SUGGEST, confirm_feature_identity, normalized_address, recent_target, sheet_swipe,
                      suggestion_target, summary)


def node(parent, name="", value="", **attrs):
    return ET.SubElement(parent, "node", {
        "package": MAPS, "resource-id": f"{MAPS}:id/{name}" if name else "",
        "class": "android.widget.TextView" if value else "android.view.ViewGroup",
        "text": value, **attrs,
    })


class UIProbeTest(unittest.TestCase):
    def setUp(self):
        self.root = ET.Element("hierarchy")
        self.page = node(self.root)

    def test_card_compares_only_main_title(self):
        node(self.page, EDITOR, QUERY)
        card = node(self.page, CARD)
        node(card, "header_place_title", "坐标")
        node(card, value=QUERY)
        evidence = summary("place", self.root, QUERY)
        self.assertTrue(evidence["editorMatchesSelection"])
        self.assertFalse(evidence["passed"])
        self.assertTrue(evidence["cardTitleIdentified"])

    def test_card_titles_must_be_unambiguous(self):
        card = node(self.page, CARD)
        node(card, "place_details_title", QUERY)
        self.assertTrue(summary("place", self.root, QUERY)["passed"])
        node(card, "place_title", QUERY)
        self.assertFalse(summary("place", self.root, QUERY)["passed"])

    def test_unnamed_line_above_actions_is_the_card_header(self):
        card = node(self.page, CARD)
        header = node(card)
        title = node(header, value="坐标", bounds="[48,1424][380,1550]")
        node(header, value=QUERY, bounds="[48,1562][480,1624]")
        actions = node(card)
        node(actions, value="Directions")
        self.assertFalse(summary("place", self.root, QUERY)["passed"])
        title.set("text", QUERY)
        self.assertTrue(summary("place", self.root, QUERY)["passed"])

    def test_native_store_arrow_and_english_address(self):
        container = node(self.page, SUGGEST)
        row = node(container, clickable="true")
        store = "星巴克(测试分店)"
        title = node(row, value=store)
        node(row, value="1.2 km")
        node(row, value="Guangzhou, Guangdong, China")
        arrow = node(row, clickable="true", **{
            "content-desc": "Activate to enter suggestion " + store + " into search bar"})
        self.assertEqual(suggestion_target(self.root, "fill", "星巴克"), (arrow, store))
        self.assertEqual(suggestion_target(self.root, "place", "星巴克"), (title, store))
        self.assertEqual(suggestion_target(self.root, "place", "广州塔"), (None, None))

    def test_common_brand_needs_selected_store_address_on_card(self):
        card = node(self.page, CARD)
        node(card, "place_title", "Starbucks")
        addr = {normalized_address("12 Example Road, Guangzhou")}
        node(card, value="Guangzhou")
        self.assertFalse(summary("place", self.root, "Starbucks", "星巴克", addr)["passed"])
        node(card, value="13 Example Road, Guangzhou")
        self.assertFalse(summary("place", self.root, "Starbucks", "星巴克", addr)["passed"])
        node(card, value="12 Example Road, Guangzhou")
        self.assertTrue(summary("place", self.root, "Starbucks", "星巴克", addr)["passed"])

    def test_expansion_starts_inside_same_peek_card_header(self):
        self.page.set("bounds", "[0,0][400,900]")
        sheet = node(self.page, "place_nested_scroll_view")
        card = node(sheet, CARD)
        header = node(card, bounds="[20,530][380,640]")
        node(header, value="Starbucks")
        node(header, value="星巴克")
        self.assertIsNone(sheet_swipe(self.root))
        node(header, value="Coffee shop")
        x, start, x2, end = map(int, sheet_swipe(self.root))
        self.assertEqual(x, x2)
        self.assertTrue(20 < x < 380 and 530 < start < 640 and 0 < end < start)
        header.set("bounds", "[20,60][380,160]")
        self.assertIsNone(sheet_swipe(self.root))

    def test_bilingual_native_card_needs_exact_subtitle_and_full_address(self):
        card = node(self.page, CARD)
        node(card, "place_title", "Starbucks Coffee")
        node(card, value="星巴克")
        selected_addr = {normalized_address("12 Example Road")}
        node(card, value="12 Example road")
        self.assertFalse(summary("place", self.root, "星巴克", "星巴克", selected_addr)["passed"])
        node(card, value="12 Example Road")
        result = summary("place", self.root, "星巴克", "星巴克", selected_addr)
        self.assertTrue(result["nativePlaceIdentityConfirmed"])
        self.assertTrue(result["passed"])
        self.assertFalse(result["cardTitleMatchesSelection"])

    def test_native_feature_matches_only_one_click_and_all_rendered_header_models(self):
        card = node(self.page, CARD)
        node(card, "place_title", "Starbucks Coffee")
        ui = summary("place", self.root, "星巴克", "星巴克")
        trace = dict(faults=0, suggestionClicks=1, clickedPlaceFeature=1,
                     checkedPlaceFeature=3, samePlaceFeature=3, placeHeaderKind=2)
        self.assertTrue(confirm_feature_identity(ui, trace))
        self.assertFalse(ui["cardTitleMatchesSelection"])
        for overrides in [dict(samePlaceFeature=2), dict(placeHeaderKind=1), dict(faults=1),
                          dict(suggestionClicks=2), dict(clickedPlaceFeature=0)]:
            self.assertFalse(confirm_feature_identity(ui, dict(trace, **overrides)))
        self.assertFalse(confirm_feature_identity(dict(ui, samePlaceSheetAfterSwipe=False), trace))

    def test_empty_suggestions_do_not_demonstrate_pause(self):
        node(self.page, EDITOR, QUERY)
        container = node(self.page, SUGGEST)
        self.assertFalse(summary("pause", self.root, QUERY)["passed"])
        node(container, value=QUERY)
        self.assertTrue(summary("pause", self.root, QUERY)["passed"])

    def test_empty_submission_needs_explicit_message_and_public_query(self):
        node(self.page, value="No results found")
        self.assertFalse(summary("keyboard", self.root, QUERY)["passed"])
        node(self.page, "search_omnibox_text_box", QUERY)
        self.assertTrue(summary("keyboard", self.root, QUERY)["emptySearchResults"])
        node(self.page, value="Can't connect to Google")
        evidence = summary("keyboard", self.root, QUERY)
        self.assertTrue(evidence["networkError"])
        self.assertFalse(evidence["emptySearchResults"])
        self.assertFalse(evidence["passed"])

    def test_empty_autocomplete_is_not_formal_search_result(self):
        node(self.page, SUGGEST)
        node(self.page, value="找不到与“广州塔”匹配的结果")
        self.assertFalse(summary("recent", self.root, QUERY)["emptySearchResults"])

    def test_sibling_recycler_requires_native_search_results_header(self):
        node(self.page, "search_omnibox_text_box", QUERY)
        rows = node(self.page, **{"class": "androidx.recyclerview.widget.RecyclerView"})
        node(rows, "place_title", QUERY)
        self.assertFalse(summary("keyboard", self.root, QUERY)["resultListVisible"])
        node(self.page, "search_results_header")
        self.assertTrue(summary("keyboard", self.root, QUERY)["passed"])
        node(self.page, SUGGEST)
        self.assertFalse(summary("keyboard", self.root, QUERY)["resultListVisible"])

    def test_settled_list_transition_does_not_imply_rows_or_empty(self):
        box = node(self.page, "search_omnibox_text_box", "另一公开词")
        listing = node(self.page, "search_list_layout")
        self.assertFalse(summary("keyboard", self.root, QUERY)["passed"])
        box.set("text", QUERY)
        evidence = summary("keyboard", self.root, QUERY)
        self.assertTrue(evidence["resultSurfaceConfirmed"])
        self.assertTrue(evidence["passed"])
        self.assertFalse(evidence["emptySearchResults"])
        self.assertEqual(evidence["visibleResultTitles"], 0)
        node(listing, **{"class": "android.widget.ProgressBar"})
        busy = summary("recent", self.root, QUERY)
        self.assertTrue(busy["resultLoading"])
        self.assertFalse(busy["passed"])

    def test_recent_heading_must_scope_click(self):
        node(self.page, EDITOR, focused="true")
        section = node(self.page)
        node(section, value="最近搜索")
        other = node(self.page, value=QUERY)
        self.assertIsNone(recent_target(self.root))
        self.page.remove(other)
        recent = node(section, value=QUERY)
        self.assertIs(recent_target(self.root), recent)
        node(section, value=QUERY)
        self.assertIsNone(recent_target(self.root))

    def test_arrows_must_belong_to_specific_suggestion(self):
        container = node(self.page, SUGGEST)
        first, second = node(container), node(container)
        node(first, value="广州塔码头")
        node(second, value=QUERY)
        node(second, "edit_query", clickable="true")
        self.assertEqual(suggestion_target(self.root, "fill"), (None, None))
        arrow = node(first, "edit_query", clickable="true")
        self.assertEqual(suggestion_target(self.root, "fill"), (arrow, "广州塔码头"))

    def test_dedicated_recent_page_can_have_no_editor(self):
        section = node(self.page, "recent_search_list")
        row = node(section, value=QUERY)
        self.assertIs(recent_target(self.root), row)
        node(self.page, SUGGEST)
        self.assertIsNone(recent_target(self.root))

    def test_search_action_is_not_selected_as_a_place(self):
        container = node(self.page, SUGGEST)
        row = node(container, clickable="true")
        title = node(row, value=QUERY)
        self.assertEqual(suggestion_target(self.root, "place"), (None, None))
        node(row, value="广东省广州市")
        self.assertEqual(suggestion_target(self.root, "place"), (title, QUERY))

    def test_filling_requires_changed_focused_editor(self):
        editor = node(self.page, EDITOR, QUERY, focused="true")
        node(node(self.page, SUGGEST), value="广州塔码头")
        self.assertFalse(summary("fill", self.root, "广州塔码头")["passed"])
        editor.set("text", "广州塔码头")
        self.assertTrue(summary("fill", self.root, "广州塔码头")["passed"])
        editor.set("focused", "false")
        self.assertFalse(summary("fill", self.root, "广州塔码头")["passed"])


if __name__ == "__main__":
    unittest.main()
