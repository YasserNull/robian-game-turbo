"""Edits a compiled AndroidManifest.xml in place, without decoding resources."""

from __future__ import annotations

import struct

ANDROID_NS = "http://schemas.android.com/apk/res/android"
NONE = 0xFFFFFFFF
STRING_POOL, XML, RESOURCE_MAP = 0x0001, 0x0003, 0x0180
START_NS, END_NS, START, END, CDATA = 0x0100, 0x0101, 0x0102, 0x0103, 0x0104
UTF8 = 1 << 8
REFERENCE, STRING, INT, BOOL = 0x01, 0x03, 0x10, 0x12
# Attribute names Android finds by resource id.
IDS = {
    "theme": 0x01010000, "name": 0x01010003, "hasCode": 0x0101000C, "exported": 0x01010010, "process": 0x01010011,
    "authorities": 0x01010018, "initOrder": 0x0101001A, "value": 0x01010024,
    "minSdkVersion": 0x0101020C, "appComponentFactory": 0x0101057A, "isSplitRequired": 0x01010591, "requiredSplitTypes": 0x0101064E,
}
NAMES = {value: key for key, value in IDS.items()}


class ManifestError(RuntimeError):
    pass


class Reference(int):
    """A value that is the id of a resource."""


class Node:
    def __init__(self, kind: int, data: bytearray):
        self.kind, self.data = kind, data

    def u32(self, at: int) -> int:
        return struct.unpack_from("<I", self.data, at)[0]


class Manifest:
    def __init__(self, raw: bytes):
        kind, header, size = struct.unpack_from("<HHI", raw)
        if kind != XML or size > len(raw):
            raise ManifestError("AndroidManifest.xml is not a compiled Android manifest")
        self.strings: list[bytes] = []
        self.ids: list[int] = []
        self.nodes: list[Node] = []
        self.utf8 = False
        at = header
        while at < size:
            kind, _, length = struct.unpack_from("<HHI", raw, at)
            if length < 8 or at + length > size:
                raise ManifestError("AndroidManifest.xml is damaged")
            chunk = raw[at:at + length]
            if kind == STRING_POOL:
                self._read_strings(chunk)
            elif kind == RESOURCE_MAP:
                self.ids = list(struct.unpack_from(f"<{(length - 8) // 4}I", chunk, 8))
            else:
                self.nodes.append(Node(kind, bytearray(chunk)))
            at += length

    # Strings stay in their stored form, so none of them changes.
    def _read_strings(self, chunk: bytes) -> None:
        _, header, _, count, styles, flags, start, _ = struct.unpack_from("<HHIIIIII", chunk)
        if styles:
            raise ManifestError("AndroidManifest.xml has styled strings, which this tool does not write")
        self.utf8 = bool(flags & UTF8)
        for offset in struct.unpack_from(f"<{count}I", chunk, header):
            at = start + offset
            if self.utf8:
                _, at = self._length8(chunk, at)
                size, at = self._length8(chunk, at)
                self.strings.append(chunk[at:at + size])
            else:
                size = struct.unpack_from("<H", chunk, at)[0]
                at += 2
                if size & 0x8000:
                    size = (size & 0x7FFF) << 16 | struct.unpack_from("<H", chunk, at)[0]
                    at += 2
                self.strings.append(chunk[at:at + size * 2])

    @staticmethod
    def _length8(chunk: bytes, at: int) -> tuple[int, int]:
        first = chunk[at]
        return ((first & 0x7F) << 8 | chunk[at + 1], at + 2) if first & 0x80 else (first, at + 1)

    def text(self, index: int) -> str:
        if index == NONE:
            return ""
        # The UTF-8 form stores characters beyond U+FFFF as surrogate pairs.
        return self.strings[index].decode("utf-8" if self.utf8 else "utf-16-le", "surrogatepass")

    def _encode(self, value: str) -> bytes:
        return value.encode("utf-8" if self.utf8 else "utf-16-le")

    def string(self, value: str) -> int:
        """The index of a plain string, added if missing."""
        encoded = self._encode(value)
        for index in range(len(self.ids), len(self.strings)):
            if self.strings[index] == encoded:
                return index
        self.strings.append(encoded)
        return len(self.strings) - 1

    def attribute_name(self, name: str) -> int:
        """The index of an attribute's name; new ones go behind the other names with an id."""
        if IDS[name] in self.ids:
            return self.ids.index(IDS[name])
        at = len(self.ids)
        self.strings.insert(at, self._encode(name))
        self.ids.append(IDS[name])
        for node in self.nodes:
            self._shift(node, at)
        return at

    @staticmethod
    def _shift(node: Node, first: int) -> None:
        places = [12]  # the comment
        if node.kind in (START_NS, END_NS, START, END):
            places += [16, 20]
        elif node.kind == CDATA:
            places += [16]
            if node.data[27] == STRING:
                places.append(28)
        if node.kind == START:
            for at in Manifest._attributes(node):
                places += [at, at + 4, at + 8]
                if node.data[at + 15] == STRING:
                    places.append(at + 16)
        for at in places:
            value = node.u32(at)
            if value != NONE and value >= first:
                struct.pack_into("<I", node.data, at, value + 1)

    @staticmethod
    def _attributes(node: Node) -> list[int]:
        start, size, count = struct.unpack_from("<HHH", node.data, 24)
        return [16 + start + i * size for i in range(count)]

    def elements(self):
        """(position, path of names) of every element."""
        path: list[str] = []
        for position, node in enumerate(self.nodes):
            if node.kind == START:
                path.append(self.text(node.u32(20)))
                yield position, "/".join(path)
            elif node.kind == END:
                path.pop()

    def attribute(self, position: int, name: str) -> tuple[int, int, int] | None:
        """(offset, type, data) of an attribute, by resource id or by plain name."""
        node = self.nodes[position]
        for at in self._attributes(node):
            index = node.u32(at + 4)
            known = NAMES.get(self.ids[index]) if index < len(self.ids) else None
            if known == name or (known is None and name not in IDS and self.text(index) == name):
                return at, node.data[at + 15], node.u32(at + 16)
        return None

    def value(self, position: int, name: str) -> str | int | None:
        found = self.attribute(position, name)
        if not found:
            return None
        return self.text(found[2]) if found[1] == STRING else found[2]

    def first(self, path: str) -> int | None:
        return next((position for position, where in self.elements() if where == path), None)

    def end_of(self, position: int) -> int:
        depth = 0
        for at in range(position, len(self.nodes)):
            depth += {START: 1, END: -1}.get(self.nodes[at].kind, 0)
            if depth == 0:
                return at
        raise ManifestError("AndroidManifest.xml has an element without an end")

    def add_element(self, parent: int, name: str, attributes: dict[str, str | int | bool]) -> None:
        ordered = sorted(attributes.items(), key=lambda item: IDS[item[0]])
        # Names first: adding one moves the plain strings.
        for key, _ in ordered:
            self.attribute_name(key)
        namespace, tag = self.string(ANDROID_NS), self.string(name)
        line = self.nodes[parent].u32(8)
        body = bytearray()
        for key, value in ordered:
            raw = NONE
            if isinstance(value, bool):
                kind, data = BOOL, NONE if value else 0
            elif isinstance(value, Reference):
                kind, data = REFERENCE, value
            elif isinstance(value, int):
                kind, data = INT, value
            else:
                kind = STRING
                raw = data = self.string(value)
            body += struct.pack("<IIIHBBI", namespace, self.attribute_name(key), raw, 8, 0, kind, data)
        start = struct.pack("<HHIIIIIHHHHHH", START, 16, 36 + len(body), line, NONE, NONE, tag, 20, 20, len(ordered), 0, 0, 0) + body
        end = struct.pack("<HHIIIII", END, 16, 24, line, NONE, NONE, tag)
        at = self.end_of(parent)
        self.nodes[at:at] = [Node(START, bytearray(start)), Node(END, bytearray(end))]

    def set_text(self, position: int, name: str, value: str) -> None:
        """Gives an attribute with a resource id this text, in the place of its old value."""
        key, namespace, text = self.attribute_name(name), self.string(ANDROID_NS), self.string(value)
        data = self.nodes[position].data
        entry = struct.pack("<IIIHBBI", namespace, key, text, 8, 0, STRING, text)
        found = self.attribute(position, name)
        if found:
            data[found[0]:found[0] + 20] = entry
            return
        # Android searches them by id, so they stay in that order; those without one come last.
        node = self.nodes[position]
        ids = [(at, self.ids[node.u32(at + 4)] if node.u32(at + 4) < len(self.ids) else NONE) for at in self._attributes(node)]
        after = [at for at, known in ids if known > IDS[name]]
        start, size, count, *special = struct.unpack_from("<HHHHHH", data, 24)
        if size != 20:
            raise ManifestError("AndroidManifest.xml has attributes of an unknown size")
        at = after[0] if after else 16 + start + 20 * count
        place = (at - 16 - start) // 20
        data[at:at] = entry
        # The id, class and style attributes are named by their place, counted from one.
        special = [index + 1 if index > place else index for index in special]
        struct.pack_into("<I", data, 4, len(data))
        struct.pack_into("<HHHHHH", data, 24, start, size, count + 1, *special)

    def set_true(self, position: int, name: str) -> None:
        """Turns a false boolean attribute true."""
        found = self.attribute(position, name)
        if found and found[1] == BOOL:
            struct.pack_into("<I", self.nodes[position].data, found[0] + 16, NONE)
            struct.pack_into("<I", self.nodes[position].data, found[0] + 8, NONE)

    def pack(self) -> bytes:
        data, offsets = bytearray(), []
        for value in self.strings:
            offsets.append(len(data))
            if self.utf8:
                units = len(value.decode("utf-8", "surrogatepass").encode("utf-16-le", "surrogatepass")) // 2
                for size in (units, len(value)):
                    data += bytes([size]) if size < 0x80 else bytes([0x80 | size >> 8, size & 0xFF])
                data += value + b"\0"
            else:
                units = len(value) // 2
                data += struct.pack("<H", units) if units < 0x8000 else struct.pack("<HH", 0x8000 | units >> 16, units & 0xFFFF)
                data += value + b"\0\0"
        data += bytes(-len(data) % 4)
        start = 28 + 4 * len(offsets)
        pool = struct.pack("<HHIIIIII", STRING_POOL, 28, start + len(data), len(offsets), 0, UTF8 if self.utf8 else 0, start, 0)
        pool += struct.pack(f"<{len(offsets)}I", *offsets) + data
        ids = struct.pack(f"<HHI{len(self.ids)}I", RESOURCE_MAP, 8, 8 + 4 * len(self.ids), *self.ids)
        body = pool + ids + b"".join(bytes(node.data) for node in self.nodes)
        return struct.pack("<HHI", XML, 8, 8 + len(body)) + body
