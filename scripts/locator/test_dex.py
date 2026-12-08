"""Regression cases where operand data contains what looks like a member access."""
import struct
import unittest

from dex import Dex, DexMethod


def method(units):
    instructions = struct.pack(f"<{len(units)}H", *units)
    dex = object.__new__(Dex)
    dex.data = bytes(4) + struct.pack("<4HII", 4, 2, 0, 0, 0, len(units)) + instructions
    dex.fields = [("Lrequest;", "source", "Lorigin;")]
    return DexMethod("Ltask;", "run", (), "V", 1, 4, dex)


class InstructionsTest(unittest.TestCase):
    def test_payload_does_not_introduce_field_access(self):
        # fill-array-data-payload containing bytes that decode as iget-object.
        units = [0x300, 2, 2, 0, 0x54, 0, 0x54, 0, 0x0e]
        run = method(units)
        registers, incoming, raw = run.code_units()
        self.assertEqual((registers, incoming, list(raw)), (4, 2, units))
        self.assertEqual(list(run.instruction_offsets()),
                         [(6, 0x54, "field", ("Lrequest;", "source", "Lorigin;")),
                          (8, 0x0e, "", None)])

    def test_literals_preserve_signed_value_and_width(self):
        run = method([0xf012, 0x15, 0x7f0b, 0x18, 0x54, 0, 0, 0, 0x0e])
        self.assertEqual(list(run.instructions()), [
            (0x12, "const", -1), (0x15, "const", 0x7f0b0000),
            (0x18, "const", 0x54), (0x0e, "", None)])

    def test_truncated_payload_cannot_produce_partial_evidence(self):
        with self.assertRaisesRegex(ValueError, "end of method"):
            list(method([0x100, 1, 0, 0, 0]).instructions())


if __name__ == "__main__":
    unittest.main()
