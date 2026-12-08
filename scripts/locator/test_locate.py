import unittest

from dex import DexClass, DexField, DexMethod
from locate import Bodies, locate


class Code:
    def __init__(self, items):
        self.items = items
        self.data = bytes(48)

    def instructions(self, offset):
        return ((pc, *item) for pc, item in enumerate(self.items[offset]))


class LocateTest(unittest.TestCase):
    def program(self, name, first, second, getter):
        owner = "L" + name + ";"
        fields = [DexField(owner, n, "I", 1) for n in (first, second)]
        code = Code({1: [(0x52, "field", (owner, first, "I")), (0xf, "", None)]})
        method = DexMethod(owner, getter, (), "I", 1, 1, code)
        return {owner: DexClass(owner, "Ljava/lang/Object;", (), 1, fields, [method])}

    def test_renaming_and_ambiguous_field_fail_closed(self):
        old = self.program("a", "b", "c", "d")
        new = self.program("x", "z", "y", "m")
        contract = {"classes": ["a"], "methods": ["a#d()"], "fields": ["a#b", "a#c"]}
        report = locate((old, new), contract, (Bodies({}), Bodies({})))
        self.assertEqual({"a": "x"}, report["classes"])
        self.assertEqual({"a#d()": "m"}, report["methods"])
        self.assertEqual({"a#b": "z"}, report["fields"])
        self.assertIn("fields a#c", report["unresolved"])

    def test_equal_class_shapes_do_not_prefer_identical_names(self):
        old = self.program("a", "b", "c", "d")
        new = self.program("a", "b", "c", "d") | self.program("x", "b", "c", "d")
        # Frozen signatures below expose no body, as in an abstract host API.
        for cls in [*old.values(), *new.values()]:
            cls.methods = []
        contract = {"classes": ["a"], "methods": [], "fields": ["a#b"]}
        report = locate((old, new), contract, (Bodies({}), Bodies({})))
        self.assertEqual({}, report["classes"])
        self.assertEqual({"a", "x"}, set(report["unresolved"]["class a"]["candidates"]))
