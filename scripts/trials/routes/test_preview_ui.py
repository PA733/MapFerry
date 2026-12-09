import contextlib
import io
import json
import unittest
import xml.etree.ElementTree as ET
from unittest.mock import patch

import verify_preview_ui as ui


def node(parent, name="", text="", **attrs):
    return ET.SubElement(parent, "node", {"package": ui.PACKAGE, "resource-id": f"{ui.PACKAGE}:id/{name}",
                                         "text": text, **attrs})


class TransitPageTest(unittest.TestCase):
    def setUp(self):
        self.root = ET.Element("hierarchy")
        self.tabs = node(self.root, "directions_mode_tabs")
        node(self.tabs, selected="true", **{"content-desc": "Public transport 46 minutes"})
        self.device = ui.Device("SERIAL")

    def sample(self):
        with patch.object(self.device, "ui", return_value=self.root), patch.object(ui.subprocess, "check_output", return_value=""):
            return self.device.sample("0", "transit")

    def test_visible_cards(self):
        listing = node(self.root, "directions_group_list")
        row = node(listing, clickable="true")
        node(row, "consistent_trip_card_eta_summary", "46 min")
        node(row, text="夜11路")
        sample = self.sample()
        self.assertTrue(ui.completed(sample))
        self.assertEqual(sample["transitPage"], {"state": "results", "rows": 1, "blank": False})
        self.assertEqual(sample["publicTransitLines"], ["夜11路"])

    def test_must_bind_line_and_duration_to_same_card(self):
        listing = node(self.root, "directions_group_list")
        node(node(listing), "consistent_trip_card_eta_summary", "25 min")
        second = node(listing)
        node(second, "consistent_trip_card_eta_summary", "200 m")
        node(second, text="APM线")
        self.assertFalse(ui.completed(self.sample()))

    def test_error_overrides_timed_tab_and_other_detail_views(self):
        node(self.root, "trip_details_summary_header", "15 min")
        node(self.root, "result_list_error_layout", "Try again")
        sample = self.sample()
        self.assertFalse(ui.completed(sample))
        self.assertEqual(sample["transitPage"], {"state": "error", "rows": 0, "blank": True})

    def test_empty_list_ignores_stale_labels(self):
        node(self.root, "consistent_trip_card_eta_summary", "25 min")
        node(self.root, "directions_group_list", "APM线")
        sample = self.sample()
        self.assertFalse(ui.completed(sample))
        self.assertEqual(sample["transitPage"], {"state": "no_visible_cards", "rows": 0, "blank": True})

    def test_current_only_reads_ui_and_omits_labels(self):
        listing = node(self.root, "directions_group_list")
        node(node(listing), "consistent_trip_card_eta_summary", "Fixture place, 25 min")
        with patch("sys.argv", ["probe", "--current", "--serial", "SERIAL"]), \
                patch.object(ui.subprocess, "check_output", return_value=ET.tostring(self.root, xml_declaration=True)) as cmd, \
                contextlib.redirect_stdout(io.StringIO()) as output:
            ui.main()
        cmd.assert_called_once_with(["adb", "-s", "SERIAL", "exec-out", "uiautomator", "dump", "/dev/tty"], timeout=20)
        self.assertEqual(json.loads(output.getvalue()), {"state": "results", "rows": 1, "blank": False})


if __name__ == "__main__":
    unittest.main()
