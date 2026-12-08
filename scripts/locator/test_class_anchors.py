import struct
from types import SimpleNamespace
import unittest

from class_anchors import discover


class Method:
    def __init__(self, owner, name, *literals):
        self.owner, self.name = owner, name
        self.params, self.returns, self.access = (), "V", 1
        self.code_offset = 4
        self.dex = SimpleNamespace(data=bytes(16) + struct.pack("<I", len(literals)))
        self.literals = literals

    def instructions(self):
        for value in self.literals:
            if isinstance(value, str):
                yield 26, "string", value
            else:
                yield 20, "const", value


class Bodies:
    def __init__(self, resources):
        self.resources = resources

    def signature(self, method):
        return len(method.literals), tuple(method.literals)


def program(*methods):
    out = {}
    for method in methods:
        cls = out.setdefault(method.owner, SimpleNamespace(
            name=method.owner, methods=[], access=1, superclass="Ljava/lang/Object;"))
        cls.methods.append(method)
    return out


class ClassAnchorTest(unittest.TestCase):
    def setUp(self):
        self.bodies = Bodies({111: "id/place_card"}), Bodies({222: "id/place_card"})
        self.a = Method("La;", "x", 111, "stable heading")

    def test_relocates_resource_and_renamed_owner(self):
        newer = Method("Lz;", "y", "new extra literal", "stable heading", 222)
        self.assertEqual(discover((program(self.a), program(newer)), {"La;"}, self.bodies),
                         {"La;": "Lz;"})

    def test_ambiguous_even_when_collision_is_outside_contract(self):
        twin = Method("Lc;", "z", 111, "stable heading")
        newer = Method("Lz;", "y", 222, "stable heading")
        self.assertFalse(discover((program(self.a, twin), program(newer)), {"La;"}, self.bodies))

    def test_split_anchor_and_single_survivor(self):
        heading = Method("Lz;", "b", "stable heading")
        card = Method("Lf;", "a", 222)
        for target in (program(heading, card), program(card)):
            self.assertFalse(discover((program(self.a), target), {"La;"}, self.bodies))


if __name__ == "__main__":
    unittest.main()
