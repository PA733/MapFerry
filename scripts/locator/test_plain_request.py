"""Exercise a relocated guard and reject a method that accepts empty query strings."""
import struct
import unittest
from types import SimpleNamespace

from dex import Dex, DexMethod
from plain_request import request_predicate


class PredicateTest(unittest.TestCase):
    def fixture(self, wrong_branch=False):
        owner, proto = "Lrequest;", "Lproto;"
        get_proto = (owner, "proto", (), proto)
        dex = object.__new__(Dex)
        dex.methods = [(owner, "hasRows", (), "Z"), (owner, "keyword", (), "Ljava/lang/String;"),
                       ("Ltext;", "absent", ("Ljava/lang/String;",), "Z"), get_proto,
                       (owner, "hasPlace", (), "Z"), ("Lrows;", "size", (), "I"),
                       ("Ljava/lang/String;", "isEmpty", (), "Z")]
        dex.fields = [(proto, "flags", "I"), (proto, "rows", "Lrows;"), (owner, "poi", "Lplace;")]
        dex.data = bytes(4)
        def method(ref, registers, code, static=False):
            start = len(dex.data)
            dex.data += struct.pack("<HHHHII", registers, 1, 0, 0, 0, len(code))
            dex.data += struct.pack(f"<{len(code)}H", *code)
            return DexMethod(*ref, 9 if static else 1, start, dex)
        has_rows = method(dex.methods[0], 1, [
            0x106e, 3, 0, 0xc, 0x54, 1, 0x1072, 5, 0, 0xa, 0x3d, 4, 0x1012, 0x228, 0x12, 0xf])
        absent = method(dex.methods[2], 1, [
            0x38, 10, 0x106e, 6, 0, 0xa, 0x39, 4, 0x12, 0x228, 0x1012, 0xf], static=True)
        has_place = method(dex.methods[4], 1, [0x54, 2, 0x38, 4, 0x1012, 0x228, 0x12, 0xf])
        guard = method((owner, "qualified", (), "Z"), 3, [
            0x106e, 0, 2, 0xa, 0x39, 31,
            0x106e, 1, 2, 0xc, 0x1071, 2, 0, 0xa, 0x38 if wrong_branch else 0x39, 21,
            0x106e, 3, 2, 0xc, 0x52, 0, 0x115, 0x4000, 0x10b5, 0x39, 10,
            0x106e, 4, 2, 0x20a, 0x239, 4, 0x1212, 0x228, 0x212, 0x20f,
        ])
        request = SimpleNamespace(methods=[has_rows, has_place, guard])
        classes = {owner: request, "Ltext;": SimpleNamespace(methods=[absent])}
        return request, classes, get_proto, guard

    def test_renamed_guard(self):
        req, classes, proto, guard = self.fixture()
        self.assertIs(request_predicate(req, classes, proto), guard)

    def test_inverted_branch_with_same_calls_and_constants(self):
        req, classes, proto, _ = self.fixture(wrong_branch=True)
        self.assertIsNone(request_predicate(req, classes, proto))

    def test_older_abi_with_only_constituent_checks(self):
        req, classes, proto, _ = self.fixture()
        req.methods.pop()
        self.assertIsNone(request_predicate(req, classes, proto))


if __name__ == "__main__":
    unittest.main()
