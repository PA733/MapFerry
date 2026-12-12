import unittest

from dex import DexClass, DexField, DexMethod
from locate import Bodies, locate, suggestion_callback, suggestion_transports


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

    def test_typed_suggestion_callback_requires_paired_owner_and_request(self):
        names = dict(zip(("Laymw;", "Layqc;", "Laync;", "Lcrbx;"), ("Lm;", "Lh;", "Lq;", "Lr;")))
        program = {name: DexClass(name, "Ljava/lang/Object;", (), 1, [], []) for name in names.values()}

        def add_sink(name, model):
            program["Lm;"].fields.append(DexField("Lm;", "active" + name, name, 2))
            program["Lh;"].fields.append(DexField("Lh;", "final" + name, name, 17))
            params = ("Lr;", "Lio/grpc/Status$Code;", "Z", "Ljava/util/List;")
            program[name] = DexClass(name, "Ljava/lang/Object;", (), 1,
                                     [DexField(name, "a", "Lm;", 16), DexField(name, "b", model, 18)],
                                     [DexMethod(name, "reply", params, "V", 1, 0, None)])

        add_sink("Lother;", "Lwrong;")
        self.assertIsNone(suggestion_callback(program, names))
        add_sink("Lfirst;", "Lq;")
        self.assertEqual("Lfirst;", suggestion_callback(program, names))
        add_sink("Lsecond;", "Lq;")
        self.assertIsNone(suggestion_callback(program, names))

    def test_suggestion_handle_and_model_must_share_the_request_and_response(self):
        names = dict(zip(("Laxma;", "Laxkb;", "Laync;", "Lcnrh;", "Lcrbx;", "Laymw;"),
                         ("Li;", "Ln;", "Lm;", "Lp;", "Lr;", "Lo;")))
        program = {name: DexClass(name, "Ljava/lang/Object;", (), 1, [], []) for name in names.values()}

        def message(name, parent="Lp;"):
            program[name] = DexClass(name, parent, (), 1, [], [])
            return program[name]

        message("Lpage;")
        message("Lpacket;")
        model = message("Lquery;", "Lm;")
        model.fields = [DexField(model.name, "data", "Lpacket;", 17)]
        program["Lo;"].fields = [DexField("Lo;", "current", "Ls;", 2)]
        sink = message("Ls;", "Ljava/lang/Object;")
        sink.fields = [DexField("Ls;", "a", "Lo;", 16), DexField("Ls;", "b", "Lm;", 18)]
        code = Code({1: [(0x54, "field", ("Lr;", "a", "Lpage;"))]})
        params = ("Lr;", "Lio/grpc/Status$Code;", "Z", "Ljava/util/List;")
        sink.methods = [DexMethod("Ls;", "reply", params, "V", 1, 1, code)]
        handle = message("Lsend;", "Ljava/lang/Object;")
        handle.interfaces = ("Li;",)
        handle.fields = [DexField(handle.name, name, ty, 17)
                         for name, ty in (("request", "Lpacket;"), ("reply", "Ls;"), ("network", "Ln;"))]
        handle.methods = [DexMethod(handle.name, "build", ("Lr;",), "V", 1, 1, code)]
        self.assertEqual(list(suggestion_transports(program, names)), [
            {"Layqc;": handle.name, "Laymt;": model.name, "Laymv;": sink.name,
             "Lcrbz;": "Lpacket;", "Lcrbv;": "Lpage;"}])
        self.assertFalse(list(suggestion_transports(program, {**names, "Lcrbv;": "Lwrong;"})))
        handle.methods = []
        self.assertFalse(list(suggestion_transports(program, names)))
