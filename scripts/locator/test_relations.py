"""Regression checks for re-used registers and R8 merged Runnable switch arms."""
import unittest
from unittest.mock import Mock

from relations import MissingEvidence, constant_before, read_before_cast, task_case, text_task_arm, unique


class CaptureTest(unittest.TestCase):
    field = ("Ltask;", "b", "Ljava/lang/Object;")
    read = (10, 0x54, "field", field, (3, 0))
    cast = (12, 0x1f, "type", "Lbuilder;", (3,))

    def test_capture_uses_same_register_and_type(self):
        arm = [self.read, self.cast, (14, 0x54, "field", self.field, (4, 0))]
        self.assertEqual(read_before_cast(arm, len(arm), 3, "Lbuilder;"), self.field)
        self.assertIsNone(read_before_cast(arm, len(arm), 3, "Loptions;"))
        self.assertIsNone(read_before_cast(arm, len(arm), 4, "Lbuilder;"))

    def test_mismatch_after_register_reuse_or_branch(self):
        for other in [(13, 0x22, "type", "Lbuilder;", (3,)),
                      (13, 0x08, "", None, (3, 262)),
                      (13, 0x38, "", None, (2,))]:
            arm = [self.read, self.cast, other]
            self.assertIsNone(read_before_cast(arm, len(arm), 3, "Lbuilder;"))

    def test_merged_task_selects_actual_discriminator(self):
        tag = ("Ltask;", "kind", "I")
        run = Mock()
        # iget v0, v1, kind; packed-switch v0, table; two return-void cases.
        units = [0x1052, 0, 0x002b, 6, 0, 0x0e, 0x0e, 0, 0x100, 2, 12, 0, 3, 0, 4, 0]
        run.code_units.return_value = (2, 1, units)
        run.instruction_offsets.return_value = [
            (0, 0x52, "field", tag), (2, 0x2b, "", None),
            (5, 0x0e, "", None), (6, 0x0e, "", None),
        ]
        self.assertEqual([r[0] for r in task_case(run, tag, 12)], [5])
        self.assertEqual([r[0] for r in task_case(run, tag, 13)], [6])
        with self.assertRaises(MissingEvidence):
            task_case(run, tag, 14)

    def test_ambiguous_semantic_anchors(self):
        with self.assertRaisesRegex(MissingEvidence, "2 candidates"):
            unique(["a", "b"], "click")
        self.assertEqual(unique(["a", "a"], "click"), "a")

    def test_task_discriminator_survives_invoke_range_setup_only(self):
        rows = [(0, 0x12, "const", 0, (5,)), (1, 0x12, "const", 0, (6,)),
                (2, 0x07, "", None, (4, 12))]
        self.assertEqual(0, constant_before(rows, 3, 5))
        for replacement in [(3, 0x54, "field", self.field, (5, 1)), (3, 0x39, "", None, (0,))]:
            self.assertIsNone(constant_before(rows + [replacement], 4, 5))

    def test_point_history_branch_never_supplies_the_text_dispatch(self):
        point = ("Ltask;", "d", "Ljava/lang/Object;")
        rows = [(0, 0x54, "field", point, (2, 0)), (2, 0x54, "field", self.field, (3, 0)),
                (4, 0x39, "", None, (2,)), (6, 0x1f, "type", "Lbuilder;", (3,)),
                (8, 0x72, "call", None, (1, 3, 4)), (11, 0x0e, "", None, (0,)),
                (12, 0x72, "call", None, (2, 3))]
        units = [0] * 16
        units[5] = 8
        text = text_task_arm(rows, units, point, self.field)
        self.assertEqual([0, 2, 6, 8, 11], [r[0] for r in text])
        self.assertEqual(self.field, read_before_cast(text, 3, 3, "Lbuilder;"))
        for changed in [(4, 0x38, "", None, (2,)), (4, 0x39, "", None, (4,))]:
            with self.assertRaises(MissingEvidence):
                text_task_arm(rows[:2] + [changed] + rows[3:], units, point, self.field)
        units[5] = 10
        with self.assertRaises(MissingEvidence):
            text_task_arm(rows, units, point, self.field)


if __name__ == "__main__":
    unittest.main()
