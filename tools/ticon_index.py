"""Builds the app's list of tide gauges with their harmonic constants, from TICON-4.

    python tools/ticon_index.py TICON_4.csv app/src/main/assets/tides/ticon_gauges.bin

TICON-4 (Hart-Davis, Dettmering & Seitz 2025, https://doi.org/10.17882/109129,
CC BY 4.0) gives 50 tidal constituents (amplitude in cm, Greenwich phase lag in
degrees) for 4,838 tide gauge records worldwide, analysed from GESLA-4. The app
predicts the tide at a gauge from them itself (AstroTide.kt), offline.

Which records are kept:
- Lake gauges are dropped; Coastal and River are kept, with their type.
- TICON's BOM records with Maritime Safety Queensland station numbers (names
  with "-h0...-aus-bom", 8 records) are dropped: against MSQ's official
  predictions at the same gauges their high and low times are 16 to 65 minutes
  early and their ranges 10 to 20% small, while the other records there agree
  within a few minutes.
- Records from sources whose times aren't UTC are dropped (EXCLUDE_SOURCES).
  Their phase lags, against the records of other sources at the same gauges
  (within 3 km, the same amplitude within 10%; M2, S2, K1 and O1): WSV, the
  German waterways, 79 to 102 minutes late at all 21 such gauges (Cuxhaven,
  Bremerhaven, Helgoland: CMEMS, BfG and UHSLC agree within 3 minutes); SFWMD,
  South Florida's canals, 3.5 to 5.5 hours early at all 11 within 10 km of a
  NOAA, UHSLC or USGS gauge (US Eastern time taken as UTC); RWS, the recent
  Dutch records, 10 to 55 minutes late (most 20 to 36) at 38 of 40 against
  RWS_HIST and CMEMS records of the same gauges. Those other records cover the
  Dutch coast and part of the German one; 87 of the 129 German gauges, most up
  the rivers, have no other record near, and there the tide model is used, as
  before 1.6.3. Two single records are dropped the same way
  (EXCLUDE_RECORDS): Tenerife (DA_MM, 75 minutes early against UHSLC and two
  CMEMS records) and Venice (CV, 48 minutes late against ISPRA and CMEMS).
- Records closer than DEDUPE_KM (1 km) to each other are the same gauge from
  different sources or periods: only the best is kept. So are records up to
  MERGE_KM (3 km) apart whose tides are the same size (the larger of M2 and K1
  within 10%, and the other within 20% or 1 cm): older records give positions
  rounded to 0.01 degrees or so, a km or two out, and an old or short copy kept
  beside the modern record put some spots on tides 10 to 55 minutes out
  (Kodiak, NOAA 1984 against the 42-year record 2.2 km away: 20 minutes late
  against NOAA's predictions; Dakar 1989; Norfolk Island 1987; Boston's
  Charlestown Navy Yard, 1877). Of 73 such pairs within 3 km whose times
  differed by 8 minutes or more, 3 are left. A record isn't merged into one
  that stopped more than MERGE_MAX_OLDER_YEARS (10) before it, as the modern
  gauge may stand somewhere else (Kings Point and Willets Point, New York).
  Best is, in order: a record that can be trusted (below) first, then
  record_quality "No obvious issues", then more years of data, then the later
  end date; on a tie a non-BOM source (UHSLC and others) first.
- Short records that can't tell constituents apart are trusted least
  (ill_conditioned): N2 and 3N2, and L2 and 3L2, differ only by the moon's
  perigee, an 8.85-year cycle, so a record of fewer than SEPARABLE_YEARS can't
  separate them, and some come out with large amplitudes of opposite phase
  that hold only for the years they were fitted on. That is taken to be so
  when 3N2 and 3L2 together are more than MAX_PAIR_SHARE (4%) of M2, S2, K1
  and O1 together: in records of 19 years or more that is 3% at most (99 in
  100), and in records of 3 years or less 3 in 10 are over 4%. Such a record
  gives way to a trusted one of the same waters (the same size of tide, as
  above) up to ILL_MERGE_KM (10 km, a gauge's reach) away; with none, it is
  kept, as the next gauge's tides, or the model's, can be further out there.
  Against NOAA's 2026 predictions at the same stations (highs and lows,
  median): Oakland Inner Harbor (3 years, 4.7%) 12 minutes, Alameda 3 km away
  used instead 9; Miami (2 years) 14, Virginia Key 5 km away instead 2;
  Woodbridge Creek (3 years, 6%) 10, Port Reading 2 km away instead 7. Kept:
  Port Morris (3 years, 38%) 47 minutes, where the next gauge (Horns Hook, 4 km
  through Hell Gate) is 83 and the model 232; Great Egg Harbor Bay (2 years,
  12%) 15, the next gauge 39 and the model 72. Nut Island (2 years, 2%) is
  trusted: 2 minutes.
- A constituent whose amplitude rounds to 0 (TICON sets those it couldn't
  estimate to almost nothing) is left out.
- In a record TICON flags for datum issues, or a coastal one it flags for
  quality control issues, SA and SSA (the yearly and half-yearly change in sea
  level) are left out when either is over SEASONAL_FLAGGED_MAX_M (0.2 m): a
  datum shift or bad data in a record shows up in them as a large seasonal
  swing, which would go into every tide and the lowest tide. Korotiti Bay (New
  Zealand) has 0.50 and 0.55 m where the gauges round it have 0.04 to 0.07;
  Cape Dor (Canada) 2.08 m. Flagged records under that agree with their
  unflagged neighbours (within 0.08 m, 9 in 10). Up rivers a large seasonal
  change is often real (river flow), so a river gauge flagged only for quality
  control keeps them.

What is stored for each gauge: a name (TICON's tide_gauge_name up to the first
"-", in words, without the codes some sources add: clean_name), latitude and
longitude (1e-5 degrees), type (coastal or river), country (ISO 3166 alpha-3),
years of data, the last year of data, the GESLA source, and the constituents:
amplitude to 0.1 mm, phase lag to 0.01 degrees.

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
is half the coastal one. TICON types none of the 210 Australian and New Zealand
records as River, so there every gauge has the coastal reach. The app takes the
nearest gauge whatever waters a spot is in, so one inside an estuary or harbour
can be used for the open coast outside it (Caddadup for Cape Bouvard, 3 km):
the tide screen names the gauge and its distance.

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
MERGE_KM = 3.0
MERGE_MAX_OLDER_YEARS = 10
ILL_MERGE_KM = 10.0
SEPARABLE_YEARS = 9
MAX_PAIR_SHARE = 0.04
SEASONAL_FLAGGED_MAX_M = 0.2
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
# GESLA sources whose times aren't UTC (see above).
EXCLUDE_SOURCES = {"WSV", "SFWMD", "RWS"}
EXCLUDE_RECORDS = {"tenerife-ten-esp-da_mm", "venezia-vene-ita-cv"}

# Codes some sources put in their names: sampling ("10minute"), vertical datum ("navd88"),
# and CMEMS's "tg" (tide gauge) at the end of the name, after "vigicrues" for France's network.
NAME_CODES = re.compile(r"^(\d+minute|navd\d+|ngvd\d+)$")
NAME_SUFFIX = re.compile(r"(vigicrues)?tg$")


def clean_name(raw, country, source=""):
    words = [w for w in raw.split("-")[0].replace("_", " ").split() if not NAME_CODES.match(w)]
    # "usgs 01392590 passaic river at newark nj": the site number before the name.
    if len(words) > 2 and words[0] == "usgs" and words[1].isdigit():
        words = words[2:]
    crms = re.fullmatch(r"crms(\d+)", words[0]) if len(words) == 1 else None
    if crms:
        # Louisiana's Coastwide Reference Monitoring System names its sites by number only.
        return "CRMS " + crms.group(1)
    if source == "CMEMS" and words:
        # "rmn_bari": Italy's national network (Rete Mareografica Nazionale).
        if words[0] == "rmn" and len(words) > 1:
            words = words[1:]
        last = NAME_SUFFIX.sub("", words[-1])
        words = words[:-1] + [last] if last else words[:-1]
        # North Sea platforms: "a121tg" is the first gauge on platform A12.
        platform = re.fullmatch(r"([a-z])(\d+)1", words[0]) if len(words) == 1 else None
        if platform:
            return f"Platform {platform.group(1).upper()}{platform.group(2)}"
    if not words:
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
        1 if ill_conditioned(rec) else 0,
        0 if rec["quality"] == QUALITY_BEST else 1,
        -rec["years"],
        -end_key(rec["end"]),
        1 if rec["source"] == "BOM" else 0,
    )


def amplitude(rec, name):
    return rec["cons"].get(name, (0.0, 0.0))[0]


def ill_conditioned(rec):
    """True for a short record whose 3N2 and 3L2 are too big to trust (see above)."""
    if rec["years"] >= SEPARABLE_YEARS:
        return False
    main = sum(amplitude(rec, c) for c in ("M2", "S2", "K1", "O1"))
    return main > 0 and (amplitude(rec, "3N2") + amplitude(rec, "3L2")) / main > MAX_PAIR_SHARE


def left_out(rec):
    """Why a record isn't used at all, or None (see the rules above)."""
    if rec["type"] not in ("Coastal", "River"):
        return "lake"
    if EXCLUDE.search(rec["raw"]):
        return "Maritime Safety Queensland station"
    if rec["source"] in EXCLUDE_SOURCES or rec["raw"] in EXCLUDE_RECORDS:
        return "times not UTC"
    return None


def look_alike(a, b):
    """True when two records' tides are the same size: the larger of M2 and K1 within 10%, the other within 20%."""
    pairs = sorted(((amplitude(a, c), amplitude(b, c)) for c in ("M2", "K1")), key=lambda p: -min(p))
    (big_a, big_b), (small_a, small_b) = pairs
    if min(big_a, big_b) < 0.05 or abs(big_a - big_b) > 0.1 * max(big_a, big_b):
        return False
    return abs(small_a - small_b) <= max(0.2 * max(small_a, small_b), 0.01)


def same_gauge(kept, rec):
    """True when a better record of the same gauge (or, for a short one that can't be trusted, the same waters) is kept already."""
    merge_km = ILL_MERGE_KM if ill_conditioned(rec) else MERGE_KM
    for k in kept:
        if abs(k["lat"] - rec["lat"]) > merge_km / 100.0:
            continue
        d = dist_km(k["lat"], k["lon"], rec["lat"], rec["lon"])
        if d < DEDUPE_KM:
            return True
        if d < merge_km and look_alike(k, rec) and not ill_conditioned(k):
            if ill_conditioned(rec):
                return True
            # Not into a record that stopped long before this one: the modern gauge may stand elsewhere.
            if end_year(k["end"]) >= end_year(rec["end"]) - MERGE_MAX_OLDER_YEARS:
                return True
    return False


def select(records):
    """Coastal and river records, one per place (see the rules above), best first."""
    kept = []
    for rec in sorted((r for r in records if left_out(r) is None), key=rank):
        if not same_gauge(kept, rec):
            kept.append(rec)
    return kept


def seasonal_left_out(rec):
    """True when SA and SSA are left out of a flagged record (see above)."""
    flagged = "datum" in rec["quality"] or (rec["quality"] != QUALITY_BEST and rec["type"] == "Coastal")
    return flagged and max(amplitude(rec, "SA"), amplitude(rec, "SSA")) > SEASONAL_FLAGGED_MAX_M


def engine_constants(rec):
    """(name, amplitude 0.1 mm, phase 0.01 degrees) in the engine's convention, zeros left out."""
    out = []
    no_seasonal = seasonal_left_out(rec)
    for name in CONSTITUENTS:
        if name not in rec["cons"] or (no_seasonal and name in ("SA", "SSA")):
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
        out += utf(clean_name(r["raw"], r["country"], r["source"]))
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
    reasons = {}
    for r in records:
        why = left_out(r)
        if why:
            reasons[why] = reasons.get(why, 0) + 1
    seasonal = sum(1 for r in kept if seasonal_left_out(r))
    print(f"{len(records)} records, {len(kept)} gauges kept ({rivers} river), {len(data)} bytes -> {dst}")
    print("left out:", ", ".join(f"{n} {why}" for why, n in sorted(reasons.items())), f"; SA and SSA left out at {seasonal}")


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
