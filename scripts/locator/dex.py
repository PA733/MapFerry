"""Read class declarations and instruction references in standard APK DEX files.

Formats: https://source.android.com/docs/core/runtime/dex-format and
https://source.android.com/docs/core/runtime/dalvik-bytecode
"""
from dataclasses import dataclass, field
from pathlib import Path
import re
import struct
import sys
from array import array
import zipfile


@dataclass(slots=True, frozen=True)
class DexField:
    owner: str
    name: str
    type: str
    access: int


@dataclass(slots=True, frozen=True)
class DexMethod:
    owner: str
    name: str
    params: tuple[str, ...]
    returns: str
    access: int
    code_offset: int
    dex: "Dex" = field(repr=False)

    def instructions(self):
        for _, op, kind, value in self.instruction_offsets():
            yield op, kind, value

    def instruction_offsets(self):
        if self.code_offset:
            yield from self.dex.instructions(self.code_offset)

    def code_units(self):
        """Return the register count, incoming argument size and instruction array."""
        if not self.code_offset:
            return 0, 0, memoryview(b"").cast("H")
        registers, incoming = struct.unpack_from("<HH", self.dex.data, self.code_offset)
        count, = struct.unpack_from("<I", self.dex.data, self.code_offset + 12)
        start = self.code_offset + 16
        end = start + 2 * count
        if end > len(self.dex.data):
            raise ValueError("truncated DEX method")
        units = memoryview(self.dex.data)[start:end].cast("H")
        if sys.byteorder != "little":
            swapped = array("H", units)
            swapped.byteswap()
            units = memoryview(swapped)
        return registers, incoming, units


@dataclass(slots=True)
class DexClass:
    name: str
    superclass: str
    interfaces: tuple[str, ...]
    access: int
    fields: list[DexField]
    methods: list[DexMethod]


def _uleb(data, pos):
    value = 0
    for shift in (0, 7, 14, 21, 28):
        byte = data[pos]
        pos += 1
        value |= (byte & 127) << shift
        if byte < 128:
            if value > 0xffffffff:
                break
            return value, pos
    raise ValueError("invalid DEX unsigned LEB128")


def _widths():
    # Indexed in 16-bit code units. Reserved opcodes keep width zero.
    widths = [0] * 256
    for n, ranges in (
        (1, ((0, 1), (4, 4), (7, 7), (10, 18), (29, 30), (33, 33),
             (39, 40), (0x7b, 0x8f), (0xb0, 0xcf))),
        (2, ((2, 2), (5, 5), (8, 8), (19, 19), (21, 22), (25, 26),
             (28, 28), (31, 32), (34, 35), (41, 41), (0x2d, 0x3d),
             (0x44, 0x6d), (0x90, 0xaf), (0xd0, 0xe2), (0xfe, 0xff))),
        (3, ((3, 3), (6, 6), (9, 9), (20, 20), (23, 23), (27, 27),
             (36, 38), (42, 44), (0x6e, 0x72), (0x74, 0x78), (0xfc, 0xfd))),
        (4, ((0xfa, 0xfb),)),
        (5, ((24, 24),)),
    ):
        for start, end in ranges:
            widths[start:end + 1] = [n] * (end - start + 1)
    return tuple(widths)


_WIDTHS = _widths()
_TYPE_OPS = frozenset((0x1c, 0x1f, 0x20, 0x22, 0x23, 0x24, 0x25))


class Dex:
    def __init__(self, data):
        self.data = data
        if not re.fullmatch(rb"dex\n(035|037|038|039|040)\x00", data[:8]):
            raise ValueError("unsupported DEX format")
        if struct.unpack_from("<III", data, 32) != (len(data), 112, 0x12345678):
            raise ValueError("invalid DEX header")
        self.strings = [self._string(pos) for (pos,) in self._table(0, "<I")]
        self.types = [self.strings[idx] for (idx,) in self._table(1, "<I")]
        protos = [(self._types(params), self.types[ret])
                  for _, ret, params in self._table(2, "<III")]
        self.fields = [(self.types[owner], self.strings[name], self.types[ty])
                       for owner, ty, name in self._table(3, "<HHI")]
        self.methods = [(self.types[owner], self.strings[name], *protos[proto])
                        for owner, proto, name in self._table(4, "<HHI")]

    def _table(self, section, fmt):
        count, pos = struct.unpack_from("<II", self.data, 56 + section * 8)
        end = pos + count * struct.calcsize(fmt)
        if end > len(self.data):
            raise ValueError("DEX table extends past end of file")
        return struct.iter_unpack(fmt, memoryview(self.data)[pos:end])

    def _types(self, pos):
        if not pos:
            return ()
        count, = struct.unpack_from("<I", self.data, pos)
        if count > (len(self.data) - pos - 4) // 2:
            raise ValueError("truncated DEX type list")
        ids = struct.unpack_from(f"<{count}H", self.data, pos + 4)
        return tuple(self.types[i] for i in ids)

    def _string(self, pos):
        _, pos = _uleb(self.data, pos)
        end = self.data.index(b"\0", pos)
        raw = self.data[pos:end]
        if raw.isascii():
            return raw.decode("ascii")
        # Modified UTF-8 encodes NUL in two bytes and encodes UTF-16
        # surrogate pairs one unit at a time. Preserve isolated surrogates.
        value = raw.replace(b"\xc0\x80", b"\0").decode("utf-8", "surrogatepass")
        if b"\xed" in raw:
            value = value.encode("utf-16-le", "surrogatepass").decode("utf-16-le", "surrogatepass")
        return value

    def classes(self):
        for idx, access, parent, interfaces, _, _, pos, _ in self._table(5, "<8I"):
            name = self.types[idx]
            fields, methods = [], []
            if pos:
                counts = []
                for _ in range(4):
                    count, pos = _uleb(self.data, pos)
                    counts.append(count)
                for section, count in enumerate(counts):
                    index = 0
                    for _ in range(count):
                        delta, pos = _uleb(self.data, pos)
                        flags, pos = _uleb(self.data, pos)
                        index += delta
                        if section < 2:
                            fields.append(DexField(*self.fields[index], flags))
                        else:
                            offset, pos = _uleb(self.data, pos)
                            methods.append(DexMethod(*self.methods[index], flags, offset, self))
            parent = self.types[parent] if parent != 0xffffffff else ""
            yield DexClass(name, parent, self._types(interfaces), access, fields, methods)

    def instructions(self, code):
        data = self.data
        count, = struct.unpack_from("<I", data, code + 12)
        pos = code + 16
        end = pos + count * 2
        if end > len(data):
            raise ValueError("truncated DEX method")
        while pos < end:
            op = data[pos]
            width = _WIDTHS[op]
            if not width:
                raise ValueError(f"unsupported DEX opcode {op:#x}")
            kind, value = "", None
            if op == 0 and data[pos + 1]:
                payload = data[pos + 1]
                size, = struct.unpack_from("<H", data, pos + 2)
                if payload == 1:  # packed-switch-payload
                    width = 4 + 2 * size
                elif payload == 2:  # sparse-switch-payload
                    width = 2 + 4 * size
                elif payload == 3:  # fill-array-data-payload
                    elements, = struct.unpack_from("<I", data, pos + 4)
                    width = 4 + (size * elements + 1) // 2
                else:
                    raise ValueError(f"unknown DEX payload {payload}")
            elif op == 0x1a or op == 0x1b:
                idx, = struct.unpack_from("<H" if op == 0x1a else "<I", data, pos + 2)
                kind, value = "string", self.strings[idx]
            elif op in _TYPE_OPS:
                idx, = struct.unpack_from("<H", data, pos + 2)
                kind, value = "type", self.types[idx]
            elif 0x52 <= op <= 0x6d:
                idx, = struct.unpack_from("<H", data, pos + 2)
                kind, value = "field", self.fields[idx]
            elif 0x6e <= op <= 0x78 or op in (0xfa, 0xfb):
                idx, = struct.unpack_from("<H", data, pos + 2)
                kind, value = "call", self.methods[idx]
            elif 0x12 <= op <= 0x19:
                kind = "const"
                if op == 0x12:
                    value = struct.unpack_from("b", data, pos + 1)[0] >> 4
                elif op in (0x13, 0x15, 0x16, 0x19):
                    value, = struct.unpack_from("<h", data, pos + 2)
                    if op == 0x15:
                        value <<= 16
                    elif op == 0x19:
                        value <<= 48
                elif op in (0x14, 0x17):
                    value, = struct.unpack_from("<i", data, pos + 2)
                else:
                    value, = struct.unpack_from("<q", data, pos + 2)
            if pos + width * 2 > end:
                raise ValueError("DEX instruction extends past end of method")
            if op != 0 or data[pos + 1] == 0:
                yield (pos - code - 16) // 2, op, kind, value
            pos += width * 2


def apk_paths(paths):
    if isinstance(paths, (str, Path)):
        paths = [paths]
    apks = []
    for path in map(Path, paths):
        if path.is_dir():
            splits = sorted(path.glob("*.apk"))
            if not splits:
                raise ValueError(f"no APKs in {path}")
            apks.extend(splits)
        else:
            apks.append(path)
    return apks


def iter_classes(paths):
    """Stream all declared classes from APKs or a directory of installed splits."""
    found_dex = False
    seen = set()
    for apk in apk_paths(paths):
        with zipfile.ZipFile(apk) as archive:
            for entry in archive.infolist():
                if not re.fullmatch(r"classes(?:[2-9]|[1-9][0-9]+)?\.dex", entry.filename):
                    continue
                found_dex = True
                try:
                    for cls in Dex(archive.read(entry)).classes():
                        if cls.name in seen:
                            raise ValueError(f"duplicate class definition {cls.name}")
                        seen.add(cls.name)
                        yield cls
                except (IndexError, struct.error, ValueError) as exc:
                    raise ValueError(f"{apk.name}/{entry.filename}: {exc}") from exc
    if not found_dex:
        raise ValueError("no DEX class files in the specified APKs")
