"""Read PE import/export names for packaging native Windows dependencies."""
from pathlib import Path
import struct


class PE:
    def __init__(self, path):
        self.data = Path(path).read_bytes()
        pe = self.u32(0x3C)
        if self.data[pe:pe + 4] != b"PE\0\0":
            raise ValueError("Not a PE file")
        count = self.u16(pe + 6)
        optional_size = self.u16(pe + 20)
        optional = pe + 24
        self.directories = optional + (112 if self.u16(optional) == 0x20B else 96)
        sections = optional + optional_size
        self.sections = []
        for index in range(count):
            offset = sections + index * 40
            virtual_size, address, raw_size, raw = struct.unpack_from("<IIII", self.data, offset + 8)
            self.sections.append((address, max(virtual_size, raw_size), raw))

    def u16(self, offset):
        return struct.unpack_from("<H", self.data, offset)[0]

    def u32(self, offset):
        return struct.unpack_from("<I", self.data, offset)[0]

    def offset(self, address):
        for start, size, raw in self.sections:
            if start <= address < start + size:
                return raw + address - start
        raise ValueError(f"Unmapped PE address {address}")

    def string(self, address):
        start = self.offset(address)
        return self.data[start:self.data.index(b"\0", start)].decode("ascii")

    def imports(self):
        address = self.u32(self.directories + 8)
        if not address:
            return []
        offset = self.offset(address)
        result = []
        while any(self.data[offset:offset + 20]):
            result.append(self.string(self.u32(offset + 12)))
            offset += 20
        return result

    def exports(self):
        address = self.u32(self.directories)
        if not address:
            return []
        offset = self.offset(address)
        count = self.u32(offset + 24)
        names = self.offset(self.u32(offset + 32))
        return [self.string(self.u32(names + index * 4)) for index in range(count)]


if __name__ == "__main__":
    import sys
    pe = PE(sys.argv[1])
    if sys.argv[2] == "exports":
        print("LIBRARY dnssd.dll\nEXPORTS")
        print("\n".join(pe.exports()))
    else:
        print("\n".join(pe.imports()))
