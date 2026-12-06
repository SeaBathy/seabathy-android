"""Builds app/src/main/assets/placenames/placenames.bin, the built-in list of named places
PlaceNames.kt reads to suggest a name for a new tide spot, with no network contact.

    python -I tools/build_place_names.py <folder with GeoNames dumps> <output placenames.bin>

The folder holds GeoNames' daily dumps (CC BY 4.0, https://www.geonames.org/), unzipped:
  cities1000.txt  from https://download.geonames.org/export/dump/cities1000.zip  (towns worldwide)
  AU.txt          from https://download.geonames.org/export/dump/AU.zip
  NZ.txt          from https://download.geonames.org/export/dump/NZ.zip
For Australia and New Zealand, towns, suburbs and localities are kept, plus the coastal and
marine features a boat spot is likely to be near (bays, reefs, islands, points, beaches,
harbours, jetties and so on). Elsewhere, towns of 1,000 people or more.

Format (big-endian, as Java's DataInputStream reads it):
  int 0x5342504E ("SBPN"), int 1 (version), int place count
  per place, sorted by latitude then longitude:
    int latitude, int longitude (1e-4 degrees), unsigned byte name length, UTF-8 name
"""
import os
import struct
import sys

MAGIC = 0x5342504E

# Populated places, minus historical, abandoned and destroyed ones.
TOWNS = {"PPL", "PPLA", "PPLA2", "PPLA3", "PPLA4", "PPLA5", "PPLC", "PPLG", "PPLL", "PPLS", "PPLX", "PPLF", "PPLR"}
# Coastal and marine features, by GeoNames class and code.
COAST = {
    "H": {"BAY", "BAYS", "BGHT", "COVE", "INLT", "HBR", "HBRX", "ANCH", "RF", "RFC", "RFX", "SHOL", "BNK", "CHN",
          "CHNM", "SD", "STRT", "LGN", "LGNS", "ESTY", "GULF", "CNFL", "PASS", "MOOR", "RDST", "ENTR"},
    "T": {"ISL", "ISLS", "ISLT", "ISLET", "ISLM", "ATOL", "PT", "PTS", "CAPE", "HDLD", "PEN", "BCH", "BCHS",
          "RK", "RKS", "SPIT", "CLF", "DUNE", "BAR"},
    "U": {"RFU", "RFSU", "BNKU", "SHLU", "SHOU", "PKU", "SMU"},
    "S": {"JTY", "WHRF", "MAR", "LTHSE", "LDNG", "PIER", "BCN", "DCKY", "QUAY"},
}


def rows(path):
    with open(path, encoding="utf-8") as f:
        for line in f:
            p = line.rstrip("\n").split("\t")
            if len(p) < 9:
                continue
            yield p[1], float(p[4]), float(p[5]), p[6], p[7], p[8]


def keep_local(fclass, code):
    return (fclass == "P" and code in TOWNS) or code in COAST.get(fclass, ())


def main(src, dst):
    places = {}
    for country in ("AU", "NZ"):
        for name, lat, lng, fclass, code, _ in rows(os.path.join(src, country + ".txt")):
            if keep_local(fclass, code):
                places.setdefault((round(lat * 1e4), round(lng * 1e4)), name)
    for name, lat, lng, fclass, code, cc in rows(os.path.join(src, "cities1000.txt")):
        if cc not in ("AU", "NZ") and fclass == "P" and code in TOWNS:
            places.setdefault((round(lat * 1e4), round(lng * 1e4)), name)
    out = bytearray(struct.pack(">iii", MAGIC, 1, 0))
    count = 0
    for (lat, lng), name in sorted(places.items()):
        b = name.strip().encode("utf-8")
        if not b:
            continue
        while len(b) > 255:  # cut on a character boundary
            name = name[:-1]
            b = name.strip().encode("utf-8")
        out += struct.pack(">iiB", lat, lng, len(b)) + b
        count += 1
    struct.pack_into(">i", out, 8, count)
    os.makedirs(os.path.dirname(dst) or ".", exist_ok=True)
    with open(dst, "wb") as f:
        f.write(out)
    print(f"{count} places, {len(out)} bytes")


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
