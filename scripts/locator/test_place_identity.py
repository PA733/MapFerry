"""A card match must compare both halves of the selected and displayed feature IDs."""
import struct
import unittest

from dex import Dex, DexMethod
from place_identity import equal_halves


def feature_equals(second_field=1, second_receiver=7):
    # Locals v0..v5, this in v6, argument in v7.
    units = [
        0x7020, 0, 0x0112, 0x0038, 21, 0x071f, 0, 0x6253, 0, 0x7453, 0,
        0x0031, 0x0402, 0x0039, 11, 0x6253, second_field,
        (second_receiver << 12) | 0x0653, second_field,
        0x0631, 0x0602, 0x0639, 3, 0x1112, 0x010f,
    ]
    dex = object.__new__(Dex)
    dex.data = bytes(4) + struct.pack("<4HII", 8, 2, 0, 0, 0, len(units))
    dex.data += struct.pack(f"<{len(units)}H", *units)
    dex.types = ["Lid;"]
    dex.fields = [("Lid;", "hi", "J"), ("Lid;", "lo", "J")]
    return DexMethod("Lid;", "equals", ("Ljava/lang/Object;",), "Z", 1, 4, dex)


class FeatureEqualityTest(unittest.TestCase):
    def test_both_halves_and_both_objects(self):
        self.assertEqual(len(equal_halves(feature_equals(), "Lid;")), 2)

    def test_repeated_half(self):
        self.assertIsNone(equal_halves(feature_equals(second_field=0), "Lid;"))

    def test_register_alias_would_compare_receiver_with_itself(self):
        self.assertIsNone(equal_halves(feature_equals(second_receiver=6), "Lid;"))


if __name__ == "__main__":
    unittest.main()
