#!/usr/bin/env python3
"""Inspect the actual APK's lib/ entries, not the AAR-only jni/ path. Missing evidence is an error."""
import argparse
import struct
import sys
import zipfile


def alignment(data):
    if len(data) < 64 or data[:4] != b"\x7fELF":
        raise ValueError("not a complete ELF header")
    endian = "<" if data[5] == 1 else ">"
    if data[4] == 2:
        phoff = struct.unpack_from(endian + "Q", data, 32)[0]
        size, count = struct.unpack_from(endian + "HH", data, 54)
        align_offset, align_type = 48, "Q"
    elif data[4] == 1:
        phoff = struct.unpack_from(endian + "I", data, 28)[0]
        size, count = struct.unpack_from(endian + "HH", data, 42)
        align_offset, align_type = 28, "I"
    else:
        raise ValueError("unknown ELF class")
    loads = []
    for i in range(count):
        offset = phoff + size * i
        if struct.unpack_from(endian + "I", data, offset)[0] == 1:
            loads.append(struct.unpack_from(endian + align_type, data, offset + align_offset)[0])
    if not loads:
        raise ValueError("no PT_LOAD segments")
    return min(loads)


def inspect(path):
    failures = 0
    with zipfile.ZipFile(path) as apk:
        libraries = [n for n in apk.namelist() if n.startswith(("lib/", "jni/")) and n.endswith(".so")]
        if not libraries:
            print("NO_LIBS: the APK supplies no native alignment evidence")
            return 2
        details = []
        for name in sorted(libraries):
            try:
                value = alignment(apk.read(name))
                good = value >= 16_384
                details.append(f"{'OK' if good else 'BAD'} {name} p_align={value}")
            except (ValueError, struct.error) as error:
                good = False
                details.append(f"BAD {name}: {error}")
            failures += not good
        print(f"{len(libraries) - failures}/{len(libraries)} 16KB-aligned")
        print("\n".join(details))
    return 1 if failures else 0


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk")
    sys.exit(inspect(parser.parse_args().apk))
