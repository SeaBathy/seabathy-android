"""Builds the app's list of tide gauges with their harmonic constants, from TICON-4.

    python tools/ticon_index.py TICON_4.csv app/src/main/assets/tides/ticon_gauges.bin

TICON-4 (Hart-Davis, Dettmering & Seitz 2025, https://doi.org/10.17882/109129,
CC BY 4.0) gives 50 tidal constituents (amplitude in cm, Greenwich phase lag in
degrees) for 4,838 tide gauge records worldwide, analysed from GESLA-4. The app
predicts the tide at a gauge from them itself (AstroTide.kt), offline.

Which records are kept:
- Lake gauges are dropped; Coastal and River are kept, with their type.
- Records closer than DEDUPE_KM (1 km) to each other are the same gauge from
  different sources or periods: only the best is kept. Best is, in order:
  record_quality "No obvious issues" first, then more years of data, then the
  later end date; on a tie a non-BOM source (UHSLC and others) first.
- TICON's BOM records with Maritime Safety Queensland station numbers (names
  with "-h0...-aus-bom", 8 records) are dropped: against MSQ's official
  predictions at the same gauges their high and low times are 16 to 65 minutes
  early and their ranges 10 to 20% small, while the other records there agree
  within a few minutes.
- A constituent whose amplitude rounds to 0 (TICON sets those it couldn't
  estimate to almost nothing) is left out.

What is stored for each gauge: a name (TICON's tide_gauge_name up to the first
"-", in words), latitude and longitude (1e-5 degrees), type (coastal or river),
country (ISO 3166 alpha-3), years of data, the last year of data, the GESLA
source, and the constituents: amplitude to 0.1 mm, phase lag to 0.01 degrees.

Phase conventions. TICON's phase lags follow NOAA's (Schureman's) arguments,
which the app's engine uses too, except for four constituents, turned to the
engine's convention here (PHASE_SHIFT):
- SIGMA1 is 180 degrees off: at 1,400+ gauges TICON's SIGMA1 lags its Q1 and
  2Q1 by about 165 degrees, where a smooth response puts it between them; and
  at Anchorage it is 176.5 degrees from NOAA's.
- 2MK5 and 2MO5 are 90 degrees off (Anchorage, against NOAA: -93 and +81).
- M1, whose convention differs from one program to the next: TICON's is NOAA's
  less 114 degrees (37 NOAA gauges, spread +-8), and NOAA's is the engine's
  plus 200.4 (fitted to NOAA's own predictions for 2026, 2030 and 2035).
At 46 NOAA gauges all other constituents NOAA also has agree within a few
degrees (M2, S2, N2, K1, O1 within 0.5). MA2, MB2, EPS2, 3N2, 3L2, T3, S3, R3,
MTM and MSQM have no NOAA counterpart to check against. Against NOAA's and
MSQ's predictions, turning MA2, MB2, EPS2, R3 or S3 by 180 degrees made the
agreement worse and T3, MTM or MSQM made no difference; 3N2 and 3L2 gave mixed
results (a year of predictions can't tell them from N2 and L2). So all are
kept as TICON gives them, unverified. Their amplitudes are small (mostly under
1 cm).

How far from a gauge its tide is used (the app, GaugeIndex): COASTAL_REACH_KM
(10 km) and RIVER_REACH_KM (5 km), closer than the 15 and 8 km used for the
Maritime Safety Queensland stations, which are much denser. Against MSQ's
official 2026 predictions at stations near a TICON gauge: within 5 km the times
are 2 to 5 minutes out (median), Shorncliffe 10 km from Brisbane Bar 5 minutes;
from 14 km on, 14 to 40 minutes (Kingfisher Bay 14 km from Urangan, Karumba Bar
15 km from Karumba, Weipa's No 2 Beacon 18 km, Pine River 16 km and the Brisbane
River 19 km from Brisbane Bar). No river gauge could be checked, so their reach
is half the coastal one.

Ties to the app: the file's constituent names must be ones AstroTide.kt knows,
and GaugeIndex reads this layout (a unit test reads the built file).

The file is big-endian, as Java's DataInputStream reads it:
  int MAGIC "TGI1", int VERSION, UTF credit,
  byte constituent count, each a UTF name (the engine's names),
  byte source count, each a UTF name,
  int gauge count, each:
    UTF name, int lat*1e5, int lon*1e5, byte type (0 coastal, 1 river),
    3 bytes country, byte source, short years, short last year,
    long mask of the constituents present (bit i = constituent i), and for each
    present constituent in order: unsigned short amplitude (0.1 mm), unsigned
    short phase lag (0.01 degrees, 0 to 35999).
"""
import csv
import math
import re
import struct
import sys

MAGIC = 0x54474931  # "TGI1"
VERSION = 1
CREDIT = "TICON-4: Hart-Davis, Dettmering & Seitz (2025), doi:10.17882/109129, CC BY 4.0"
DEDUPE_KM = 1.0
COASTAL_REACH_KM = 10  # GaugeIndex.COASTAL_REACH_KM
RIVER_REACH_KM = 5  # GaugeIndex.RIVER_REACH_KM

# TICON's names to the engine's.
NAMES = {"SGM": "SIGMA1", "EP2": "EPS2"}

# Degrees added to TICON's phase lag to give the engine's (see above).
PHASE_SHIFT = {"SIGMA1": 180.0, "2MK5": 90.0, "2MO5": -90.0, "M1": -86.4}

# The engine's constituents, in the file's order (AstroTide.kt must know them all).
CONSTITUENTS = [
    "M2", "S2", "N2", "K2", "K1", "O1", "P1", "Q1", "2N2", "MU2", "NU2", "L2", "T2", "R2",
    "LAMBDA2", "EPS2", "MA2", "MB2", "MKS2", "3N2", "3L2", "2SM2", "J1", "OO1", "M1", "S1",
    "2Q1", "SIGMA1", "RHO1", "M3", "S3", "T3", "R3", "M4", "MS4", "MN4", "N4", "S4",
    "2MK5", "2MO5", "M6", "2MS6", "M8", "SA", "SSA", "MM", "MF", "MSF", "MTM", "MSQM",
]

QUALITY_BEST = "No obvious issues"
EXCLUDE = re.compile(r"-h\d{6}[a-z]-aus-bom$")


def clean_name(raw, country):
    words = raw.split("-")[0].replace("_", " ").split()
    out = []
    for i, w in enumerate(words):
        if country in ("USA", "CAN") and len(w) == 2 and i == len(words) - 1 and i > 0:
            out.append(w.upper())
        else:
            out.append(w[:1].upper() + w[1:])
    return " ".join(out)


def end_year(text):
    return int(text.strip().split("/")[-1])


def end_key(text):
    d, m, y = (int(x) for x in text.strip().split("/"))
    return y * 10000 + m * 100 + d


def dist_km(lat1, lon1, lat2, lon2):
    p1, p2 = math.radians(lat1), math.radians(lat2)
    a = math.sin((p2 - p1) / 2) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(math.radians(lon2 - lon1) / 2) ** 2
    return 6371.0 * 2 * math.asin(min(1.0, math.sqrt(a)))


def read_records(path):
    """TICON records (one per gauge name and position) with their constituents in metres and degrees."""
    records = {}
    with open(path, newline="", encoding="utf-8") as f:
        for r in csv.DictReader(f):
            key = (r["tide_gauge_name"], r["lat"], r["lon"])
            rec = records.get(key)
            if rec is None:
                rec = records[key] = {
                    "raw": r["tide_gauge_name"],
                    "lat": float(r["lat"]),
                    "lon": float(r["lon"]),
                    "type": r["type"],
                    "country": r["country"],
                    "source": r["gesla_source"].replace("gesla4.", ""),
                    "quality": r["record_quality"],
                    "years": float(r["years_of_obs"]),
                    "end": r["end_date"],
                    "cons": {},
                }
            name = NAMES.get(r["con"], r["con"])
            rec["cons"][name] = (float(r["amp"]) / 100.0, float(r["pha"]))
    return list(records.values())


def rank(rec):
    """Sort key: best record first."""
    return (
        0 if rec["quality"] == QUALITY_BEST else 1,
        -rec["years"],
        -end_key(rec["end"]),
        1 if rec["source"] == "BOM" else 0,
    )


def select(records):
    """Coastal and river records, one per place (see the rules above), best first."""
    kept = []
    usable = (r for r in records if r["type"] in ("Coastal", "River") and not EXCLUDE.search(r["raw"]))
    for rec in sorted(usable, key=rank):
        if any(abs(k["lat"] - rec["lat"]) < 0.02 and dist_km(k["lat"], k["lon"], rec["lat"], rec["lon"]) < DEDUPE_KM for k in kept):
            continue
        kept.append(rec)
    return kept


def engine_constants(rec):
    """(name, amplitude 0.1 mm, phase 0.01 degrees) in the engine's convention, zeros left out."""
    out = []
    for name in CONSTITUENTS:
        if name not in rec["cons"]:
            continue
        amp, pha = rec["cons"][name]
        a = int(round(amp * 10000.0))
        if a <= 0:
            continue
        if a > 0xFFFF:
            raise ValueError(f"{rec['raw']} {name} amplitude {amp} m too big for the file")
        p = int(round(((pha + PHASE_SHIFT.get(name, 0.0)) % 360.0) * 100.0)) % 36000
        out.append((name, a, p))
    return out


def utf(s):
    b = s.encode("utf-8")
    return struct.pack(">H", len(b)) + b


def build(records):
    kept = select(records)
    kept.sort(key=lambda r: (r["lat"], r["lon"]))
    sources = sorted({r["source"] for r in kept})
    out = bytearray()
    out += struct.pack(">ii", MAGIC, VERSION)
    out += utf(CREDIT)
    out += struct.pack(">B", len(CONSTITUENTS))
    for c in CONSTITUENTS:
        out += utf(c)
    out += struct.pack(">B", len(sources))
    for s in sources:
        out += utf(s)
    out += struct.pack(">i", len(kept))
    for r in kept:
        cons = engine_constants(r)
        mask = 0
        for name, _, _ in cons:
            mask |= 1 << CONSTITUENTS.index(name)
        country = (r["country"] + "   ")[:3].encode("ascii")
        out += utf(clean_name(r["raw"], r["country"]))
        out += struct.pack(">ii", int(round(r["lat"] * 1e5)), int(round(r["lon"] * 1e5)))
        out += struct.pack(">B", 1 if r["type"] == "River" else 0)
        out += country
        out += struct.pack(">B", sources.index(r["source"]))
        out += struct.pack(">hh", int(round(r["years"])), end_year(r["end"]))
        out += struct.pack(">q", mask)
        for _, a, p in cons:
            out += struct.pack(">HH", a, p)
    return bytes(out), kept


def main(src, dst):
    records = read_records(src)
    data, kept = build(records)
    with open(dst, "wb") as f:
        f.write(data)
    rivers = sum(1 for r in kept if r["type"] == "River")
    print(f"{len(records)} records, {len(kept)} gauges kept ({rivers} river), {len(data)} bytes -> {dst}")


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
