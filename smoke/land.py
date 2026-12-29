"""Reads a world's chunks from its files, by code of its own: what the mod says it removed is checked with it."""

import gzip
import pathlib
import re
import struct
import zlib


def nbt(raw):
    at = 0

    def take(form):
        nonlocal at
        size = struct.calcsize(form)
        value = struct.unpack_from(form, raw, at)
        at += size
        return value[0]

    def text():
        nonlocal at
        n = take(">H")
        at += n
        return raw[at - n:at].decode("utf-8", "replace")

    def array(form, size):
        nonlocal at
        n = take(">i")
        at += n * size
        return struct.unpack_from(f">{n}{form}", raw, at - n * size)

    def value(kind):
        if kind in (1, 2, 3, 4, 5, 6):
            return take({1: ">b", 2: ">h", 3: ">i", 4: ">q", 5: ">f", 6: ">d"}[kind])
        if kind == 7:
            return array("b", 1)
        if kind == 8:
            return text()
        if kind == 9:
            inner, n = take(">B"), take(">i")
            return [value(inner) for _ in range(n)]
        if kind == 10:
            out = {}
            while (inner := take(">B")) != 0:
                name = text()
                out[name] = value(inner)
            return out
        return array("i", 4) if kind == 11 else array("q", 8)

    take(">B")
    text()
    return value(10)


def chunks(folder):
    """{(x, z): where it is in its file} of a region, entities or poi folder."""
    out = {}
    for file in pathlib.Path(folder).glob("r.*.mca"):
        rx, rz = map(int, re.fullmatch(r"r\.(-?\d+)\.(-?\d+)\.mca", file.name).groups())
        table = file.read_bytes()[:4096]
        for i in range(len(table) // 4):
            place = struct.unpack_from(">I", table, i * 4)[0]
            if place:
                out[rx * 32 + i % 32, rz * 32 + i // 32] = place
    return out


def chunk(folder, x, z):
    raw = (pathlib.Path(folder) / f"r.{x >> 5}.{z >> 5}.mca").read_bytes()
    place = struct.unpack_from(">I", raw, ((z & 31) * 32 + (x & 31)) * 4)[0]
    if not place:
        return None
    start = (place >> 8) * 4096
    length, kind = struct.unpack_from(">IB", raw, start)
    data = raw[start + 5:start + 4 + length]
    return nbt({1: gzip.decompress, 2: zlib.decompress, 3: bytes}[kind](data))


def time_spent(chunk):
    return chunk.get("Level", chunk).get("InhabitedTime", 0)


def ground(chunk):
    """The height of the land in each column, without water, leaves and what else grows on it."""
    maps = chunk.get("Level", chunk).get("Heightmaps", {})
    if "OCEAN_FLOOR" not in maps or "MOTION_BLOCKING_NO_LEAVES" not in maps:
        return None

    def numbers(packed):
        each = -(-256 // len(packed))
        bits = 64 // each
        return [(packed[i // each] & (1 << 64) - 1) >> i % each * bits & (1 << bits) - 1 for i in range(256)]

    return [min(a, b) for a, b in zip(numbers(maps["OCEAN_FLOOR"]), numbers(maps["MOTION_BLOCKING_NO_LEAVES"]))]


def alike(a, b):
    """The same land: what grows on it, bamboo above all, may come out another way. Other land shares hardly a height."""
    return sum(x == y for x, y in zip(a, b)) >= 0.4 * len(a)


def change_seed(world):
    """In whichever file this version keeps it. The world must be closed."""
    done = 0
    for file in [world / "level.dat", *(world / "data").rglob("*.dat")]:
        raw = gzip.decompress(file.read_bytes())
        new, n = re.subn(rb"(\x04\x00\x04seed).{8}", lambda m: m[1] + struct.pack(">q", 8675309), raw, flags=re.S)
        if n:
            file.write_bytes(gzip.compress(new))
            done += n
    if not done:
        raise ValueError("no seed found")
