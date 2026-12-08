"""Regression checks for re-used registers and R8 merged Runnable switch arms."""
import unittest
from unittest.mock import Mock

from relations import MissingEvidence, read_before_cast, task_case, unique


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


if __name__ == "__main__":
    unittest.main()
