"""Builds app/src/main/assets/ne_land.bin, the built-in world land outline Coastline.kt reads.

    python -I tools/build_ne_land.py <ne_10m_land.geojson> <output ne_land.bin>

The input is Natural Earth's 1:10m land (public domain), version 5.1.2:
https://raw.githubusercontent.com/nvkelso/natural-earth-vector/v5.1.2/geojson/ne_10m_land.geojson

Format (big-endian, as Java's DataInputStream reads it):
  int 0x53424C44 ("SBLD"), int 1 (version), int polygon count
  per polygon: float south, west, north, east (of all its rings), int ring count
  per ring: int point count, then the first point as two ints (latitude, longitude in 1e-5
            degrees), then each next point as two zigzag varint deltas from the one before
"""
import json
import struct
import sys

MAGIC = 0x53424C44


def varint(v):
    out = bytearray()
    while True:
        b = v & 0x7F
        v >>= 7
        if v:
            out.append(b | 0x80)
        else:
            out.append(b)
            return bytes(out)


def zigzag(v):
    return (v << 1) ^ (v >> 31)


def main(src, dst):
    feats = json.load(open(src, encoding="utf-8"))["features"]
    polys = []
    for f in feats:
        g = f["geometry"]
        polys += [g["coordinates"]] if g["type"] == "Polygon" else g["coordinates"]
    out = bytearray(struct.pack(">iii", MAGIC, 1, len(polys)))
    for rings in polys:
        lats = [p[1] for r in rings for p in r]
        lons = [p[0] for r in rings for p in r]
        out += struct.pack(">ffffi", min(lats), min(lons), max(lats), max(lons), len(rings))
        for r in rings:
            pts = [(round(p[1] * 1e5), round(p[0] * 1e5)) for p in r]
            out += struct.pack(">iii", len(pts), pts[0][0], pts[0][1])
            for (a0, b0), (a1, b1) in zip(pts, pts[1:]):
                out += varint(zigzag(a1 - a0) & 0xFFFFFFFF) + varint(zigzag(b1 - b0) & 0xFFFFFFFF)
    open(dst, "wb").write(out)
    print(f"{dst}: {len(polys)} polygons, {len(out)} bytes")


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
