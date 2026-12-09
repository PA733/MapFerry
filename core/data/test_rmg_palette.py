import unittest
from unittest.mock import patch

import rmg_palette


class PaletteTest(unittest.TestCase):
    def test_aliases_preserve_distinct_services(self):
        self.assertIn("坂田线", rmg_palette.aliases("10号线（坂田线）", "深圳"))
        self.assertIn("4号线大兴线", rmg_palette.aliases("4号线/大兴线", "北京"))
        self.assertNotIn("6号线", rmg_palette.aliases("6号线支线", "深圳"))
        self.assertNotIn("8号线", rmg_palette.aliases("8号线（原）", "深圳"))
        self.assertNotIn("19号线", rmg_palette.aliases("19号线（规划中）", "上海"))

    def test_conflicts_and_existence(self):
        source = {
            "甲": ({"2号线": {"EEEEEE"}, "8号线": {"111111"}, "20号线": {"333333"}}, {}),
            "乙": ({"2号线": {"BBBBBB"}}, {}),
        }
        route = ("100000", "甲", "2号线/8号线", "ABCDEF", "123400000001")
        second = ("200000", "乙", "2号线", "ABCDEF", "")
        with patch.object(rmg_palette, "snapshot", return_value=source), patch.object(rmg_palette, "REVIEWED", {}):
            out = rmg_palette.enrich([route, second])
        self.assertEqual(out, [route, ("200000", "乙", "2号线", "BBBBBB", "")])


if __name__ == "__main__":
    unittest.main()
