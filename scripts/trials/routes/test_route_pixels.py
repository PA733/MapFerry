import unittest
import xml.etree.ElementTree as ET
from unittest.mock import patch

import numpy as np
from PIL import Image, ImageDraw

import verify_route_pixels as pixels


# Deliberately synthetic silhouettes. These tests do not need a private capture or Maps APK.
class RoutePixelTest(unittest.TestCase):
    def setUp(self):
        self.masks = {}
        for name, points in {"walk": [(3, 0), (7, 5), (6, 10), (0, 10)],
                             "bus": [(0, 0), (10, 0), (10, 10), (0, 10)],
                             "metro": [(0, 5), (7, 0), (14, 5), (7, 10)],
                             "chevron": [(0, 0), (4, 0), (9, 5), (4, 10), (0, 10), (5, 5)]}.items():
            im = Image.new("L", (16, 12))
            ImageDraw.Draw(im).polygon(points, 255)
            self.masks[name] = pixels.tight(np.asarray(im) > 0)

    def strip(self, *icons, reverse=False):
        row = Image.new("RGB", (len(icons) * 20 + 12, 26), "black" if reverse else "white")
        for i, name in enumerate(icons):
            alpha = Image.fromarray(self.masks[name].astype(np.uint8) * 255)
            box = (5 + i * 20, 4)
            row.paste("white" if reverse else "black", (*box, box[0] + alpha.width, box[1] + alpha.height), alpha)
        return row

    def test_pixel_check_requires_shapes_not_chips_or_arrows(self):
        badge = Image.new("RGB", (80, 26), "red")
        old = pixels.glyphs([("gap", self.strip("chevron")), ("chip", badge),
                             ("gap", self.strip("chevron"))], self.masks)
        self.assertEqual(old, ["chevron", "chip", "chevron"])
        self.assertFalse(pixels.complete(old, ["walk", "ride", "chevron"]))
        self.assertEqual(pixels.glyphs([("gap", self.strip())], self.masks), [])
        fixed = pixels.glyphs([("gap", self.strip("walk", "chevron", "metro", reverse=True)),
                               ("chip", badge), ("gap", self.strip("chevron", "bus")),
                               ("chip", badge), ("gap", self.strip("chevron", "walk"))], self.masks)
        self.assertEqual(fixed, ["walk", "chevron", "metro", "chip", "chevron", "bus", "chip", "chevron", "walk"])
        self.assertTrue(pixels.complete(fixed, ["walk", "ride", "ride", "chevron"]))
        fixed.pop(4)
        self.assertFalse(pixels.complete(fixed, ["walk", "ride", "chevron"]))

    def test_vehicle_must_fill_the_compound_drawable_slot(self):
        # The badge text starts after the native compound drawable. Never scan arbitrary letters.
        widget = Image.new("RGB", (120, 26), "white")
        draw = ImageDraw.Draw(widget)
        draw.rectangle((28, 2, 118, 24), fill="blue")
        draw.text((34, 5), "M12", fill="white")
        self.assertEqual(pixels.glyphs([("chip", widget)], self.masks), ["chip"])
        slot = self.strip("metro")
        widget.paste(slot.crop((0, 0, 26, 26)), (0, 0))
        self.assertEqual(pixels.glyphs([("chip", widget)], self.masks), ["metro", "chip"])
        # On RTL Android the drawable stays unmirrored, on the opposite edge of the label.
        rtl = Image.new("RGB", widget.size, "blue")
        rtl.paste(slot.crop((0, 0, 26, 26)), (94, 0))
        self.assertEqual(pixels.glyphs([("chip", rtl)], self.masks, rtl=True), ["metro", "chip"])
        self.assertEqual(pixels.glyphs([("chip", rtl)], self.masks), ["chip"])
        # A neighbouring letter intruding on the icon crop must make the whole slot unrecognisable.
        ImageDraw.Draw(widget).rectangle((22, 0, 25, 25), fill="black")
        self.assertEqual(pixels.glyphs([("chip", widget)], self.masks), ["chip"])

    def test_find_gaps_and_labelled_widgets_in_summary_strip(self):
        root = ET.fromstring("""<hierarchy><node package="com.google.android.apps.maps" resource-id="directions_group_list">
             <node class="android.view.ViewGroup" bounds="[4,10][120,30]">
                <node class="android.widget.TextView" bounds="[24,10][50,30]" text="23路"/>
                <node class="android.widget.TextView" bounds="[80,10][90,30]" text="42路"/>
             </node></node></hierarchy>""")
        self.assertEqual(pixels.strips(root), [[("gap", (4, 10, 24, 30)), ("chip", (24, 10, 50, 30)),
                                                ("gap", (50, 10, 80, 30)), ("chip", (80, 10, 90, 30)),
                                                ("gap", (90, 10, 120, 30))]])

    def test_exact_bubble_text_no_false_positive_from_map_addresses(self):
        self.assertEqual(pixels.parse_minutes("0 min"), 0)
        self.assertEqual(pixels.parse_minutes("10 min"), 10)
        self.assertEqual(pixels.parse_minutes("1 hr 20 min"), 80)
        self.assertIsNone(pixels.parse_minutes("Street 0 min A"))
        self.assertIsNone(pixels.parse_minutes(" \n "))

    def test_unavailable_ocr_never_passes(self):
        with patch.object(pixels.shutil, "which", return_value=None):
            self.assertEqual(pixels.map_eta(self.strip(), (0, 0, 10, 10), 25), "not-blue-bubble")
            self.assertEqual(pixels.map_eta(Image.new("RGB", (100, 20), "blue"), (0, 0, 10, 10), 25), "ocr-unavailable")


if __name__ == "__main__":
    unittest.main()
