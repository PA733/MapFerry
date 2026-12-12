import unittest
from types import SimpleNamespace
from member_anchors import _layer_constructor, result_layer, suggest


class TestMethod:
    code_offset = 4
    access = 8
    name = "<clinit>"
    params = ()
    returns = "V"

    def __init__(self, owner, fields, store=2):
        self.units, self.decoded = [], []
        for name, literal in fields:
            self.emit([0x0222, 0], 0x22, "type", owner)
            self.emit([0x0313, 0], 0x13, "const", literal)
            self.emit([0x2070, 0, 0x0032], 0x70, "call", (owner, "<init>", ("I",), "V"))
            self.emit([0x69 | (store << 8), 0], 0x69, "field", (owner, name, owner))

    def emit(self, units, op, kind, value):
        self.decoded.append((len(self.units), op, kind, value))
        self.units.extend(units)

    def code_units(self):
        return 4, 0, self.units

    def instruction_offsets(self):
        return iter(self.decoded)


def program(owner, fields, store=2):
    return {owner: SimpleNamespace(methods=[TestMethod(owner, fields, store)])}


class MemberAnchorsTest(unittest.TestCase):
    def pair(self, rhs):
        a = program("La;", [("g", 84)])
        src = ("La;", "g", "La;")
        fields, calls = suggest((a, rhs), [SimpleNamespace(resources={})]*2,
                                {"La;": "Lz;"}, {src}, set())
        return fields.get(src)

    def test_layer_tracks_arguments_and_allocated_list_through_registers(self):
        m = TestMethod("Ll;", [])
        m.name = "<init>"
        m.params = ("Lr;", "Lc;")
        # v1=this, v2=renderer, v3=limit. v0 holds a newly constructed row list.
        m.code_units = lambda: (4, 3, m.units)
        m.emit([0x1070, 0, 1], 0x70, "call", ("Ljava/lang/Object;", "<init>", (), "V"))
        m.emit([0x0022, 0], 0x22, "type", "Ljava/util/ArrayList;")
        m.emit([0x1070, 0, 0], 0x70, "call", ("Ljava/util/ArrayList;", "<init>", (), "V"))
        for reg, name in ((3, "x"), (0, "z"), (2, "y")):
            m.emit([0x105b | reg << 8, 0], 0x5b, "field", ("Ll;", name, "Ljava/lang/Object;"))
        m.emit([0x0e], 0x0e, "", None)
        layer = {"Ll;": SimpleNamespace(name="Ll;", methods=[m])}
        self.assertEqual(result_layer(layer, *m.params), "Ll;")
        roles = _layer_constructor(layer, "Ll;", *m.params)
        self.assertEqual({k: ref[1] for k, ref in roles.items()},
                         {"rows": "z", "limit": "x", "renderer": "y"})
        layer["Ll;"].methods.append(m)
        self.assertFalse(_layer_constructor(layer, "Ll;", *m.params))
        self.assertIsNone(result_layer(layer, *m.params))

    def test_typed_constant_initializer(self):
        rhs = program("Lz;", [("p", 73), ("a", 84)])
        self.assertEqual(self.pair(rhs), ("Lz;", "a", "Lz;"))

    def test_rejects_duplicate_literals_or_wrong_register(self):
        self.assertIsNone(self.pair(program("Lz;", [("p", 84), ("a", 84)])))
        self.assertIsNone(self.pair(program("Lz;", [("a", 84)], store=0)))


if __name__ == "__main__":
    unittest.main()
