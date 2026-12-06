"""Marine park zones for SeaBathy, rebuilt from each authority's own zoning, by zone NAME.

IUCN categories don't say what's allowed (Habitat Protection on the Great Barrier Reef is VI,
some NSW Sanctuary Zones are IV, island land is II), so every zone is classed by its official
zone type:
  nt   no-take: sanctuary, marine national park, national park zone, preservation, scientific
       research, restricted access, and WA's fishing prohibition orders
  lim  limited fishing: habitat protection, conservation park, buffer, recreational use,
       special purpose (except the trawl and mining-exclusion kinds)
  gen  fishing under the usual rules: general use, multiple use, general managed use, the rest
Island and land zones are left out.

Sources (all CC BY or CC BY 4.0):
  Commonwealth: Australian Marine Parks zones, DCCEEW
  Great Barrier Reef Marine Park: GBRMPA zoning
  Queensland: GBR Coast, Moreton Bay and Great Sandy marine park zones, Queensland Government
  NSW: NSW Marine Protected Areas, NSW DPI Fisheries
  SA: Marine Park Zoning, SA Department for Environment and Water
  WA: Fisheries Guide prohibition orders (DPIRD-061), WA DPIRD; park outlines from CAPAD 2024,
      whose WA marine park parts with IUCN Ia are the sanctuary zones (used where DPIRD has no order)
  TAS: Tasmanian Marine Reserves, the LIST (State of Tasmania, CC BY 3.0 AU); other areas CAPAD
  VIC, NT: CAPAD 2024 (DCCEEW), by reserve type

    python -I tools/zones/build_zones.py --raw <download cache folder> --out <output folder>

Needs Python 3.10+ and shapely 2. Downloads are cached in the --raw folder (keep it outside the
repo); --refresh downloads them again. An empty or failed download is never cached. CAPAD comes
from fetch_capad.py, run first with the same --raw folder.
Writes zones.geojson (copy it to app/src/main/assets/zones/) and zones_report.txt.
"""
import argparse
import datetime
import io
import json
import os
import re
import sys
import urllib.parse
import urllib.request
import zipfile

from shapely.geometry import shape, mapping, Point, Polygon, MultiPolygon
from shapely.ops import unary_union
from shapely.strtree import STRtree
from shapely.validation import make_valid

ap = argparse.ArgumentParser()
ap.add_argument("--raw", default="raw", help="download cache folder")
ap.add_argument("--out", default="app_data", help="output folder")
ap.add_argument("--refresh", action="store_true", help="download every source again")
ARGS = ap.parse_args()
RAW = ARGS.raw
OUT = ARGS.out
UA = {"User-Agent": "SeaBathy data build"}
os.makedirs(RAW, exist_ok=True)
os.makedirs(OUT, exist_ok=True)
WARNINGS = []


def warn(msg):
    WARNINGS.append(msg)
    print("WARNING:", msg, file=sys.stderr)


def get(url, params=None, raw=False):
    if params:
        url += "?" + urllib.parse.urlencode(params)
    data = urllib.request.urlopen(urllib.request.Request(url, headers=UA), timeout=300).read()
    if raw:
        return data
    d = json.loads(data)
    if isinstance(d, dict) and "error" in d:
        raise RuntimeError(f"{url}: {d['error']}")
    return d


def arcgis(url, where="1=1", fields="*", offset_deg="0.00005"):
    feats, offset = [], 0
    while True:
        page = get(url + "/query", {"where": where, "outFields": fields, "outSR": "4326", "returnGeometry": "true",
                                    "maxAllowableOffset": offset_deg, "geometryPrecision": "6",
                                    "resultOffset": offset, "resultRecordCount": 1000, "f": "geojson"})
        if "features" not in page:
            raise RuntimeError(f"{url}: no features in the reply")
        feats += page["features"]
        if len(page["features"]) < 1000:
            return feats
        offset += 1000


def cached(name, fetch):
    """The cached copy of a download, fetched when missing, empty or --refresh. Empty replies
    are not cached, so a source that comes back later is picked up on the next build."""
    p = os.path.join(RAW, name)
    if os.path.exists(p) and not ARGS.refresh:
        d = json.load(open(p))
        if d:
            return d
    d = fetch()
    if not d:
        warn(f"{name}: the source returned nothing")
        return d
    json.dump(d, open(p, "w"))
    return d


SA_CODES = {"SZ": "Sanctuary Zone", "RAZ": "Restricted Access Zone", "RAZ_D": "Restricted Access Zone",
            "RAZ_L": "Restricted Access Zone", "HPZ": "Habitat Protection Zone", "GMUZ": "General Managed Use Zone"}
MONTHS = {m: i + 1 for i, m in enumerate(("january", "february", "march", "april", "may", "june", "july",
                                          "august", "september", "october", "november", "december"))}


def classify(zone):
    z = (zone or "").lower().strip()
    if not z:
        return None
    if "island" in z and ("commonwealth" in z or z.strip() in ("island", "islands")):
        return None
    if any(k in z for k in ("sanctuary", "marine national park", "national park zone", "preservation",
                            "scientific research", "restricted access", "prohibition on fishing",
                            "prohibition on recreational fishing", "closed waters", "no-take")):
        return "nt"
    if "special purpose" in z and ("trawl" in z or "mining" in z):
        return "gen"
    if any(k in z for k in ("habitat protection", "conservation park", "buffer", "recreational use", "special purpose",
                            "estuarine conservation", "aquatic reserve", "restricted take")):
        return "lim"
    return "gen"


rows = []  # (state, park, zone type, class, source, geometry)
SEASON = {}  # (state, park, zone) -> ("MM-DD", "MM-DD") for zones that apply part of the year


def add(state, park, zone, src, geom_json, cls=None):
    if not geom_json:
        return
    c = cls or classify(zone)
    if c is None:
        return
    try:
        g = make_valid(shape(geom_json))
    except Exception:
        return
    polys = [p for p in getattr(g, "geoms", [g]) if p.geom_type in ("Polygon", "MultiPolygon")]
    if not polys:
        return
    rows.append((state, (park or "").strip(), (zone or "").strip(), c, src, unary_union(polys)))


# Commonwealth
for f in cached("amp_zones.json", lambda: arcgis(
        "https://gis.environment.gov.au/gispubmap/rest/services/ogc_services/Australian_Marine_Parks/MapServer/0",
        fields="RESNAME,ZONENAME")):
    p = f["properties"]
    add("COM", p.get("RESNAME"), p.get("ZONENAME"), "DCCEEW", f.get("geometry"))

# Great Barrier Reef Marine Park
for f in cached("gbrmpa_zones.json", lambda: arcgis(
        "https://services-ap1.arcgis.com/8gXWSCxaJlFIfiTr/arcgis/rest/services/Great_Barrier_Reef_Marine_Park_Zoning/FeatureServer/1",
        fields="TYPE,NAME")):
    p = f["properties"]
    t = p.get("TYPE") or ""
    zone = t if t.lower().endswith("zone") or "islands" in t.lower() else f"{t} Zone"
    add("COM", "Great Barrier Reef", zone, "GBRMPA", f.get("geometry"))

# Queensland state marine parks
QLD = "https://spatial-gis.information.qld.gov.au/arcgis/rest/services/Environment/ParksMarineProtectedAreas/MapServer"
for f in cached("qld_gbrcoast.json", lambda: arcgis(QLD + "/1", fields="marinepark,zone")):
    p = f["properties"]
    add("QLD", p.get("marinepark") or "Great Barrier Reef Coast", p.get("zone"), "Qld Gov", f.get("geometry"))
for layer, park, name in ((2, "Moreton Bay", "qld_moreton.json"), (15, "Great Sandy", "qld_greatsandy.json")):
    for f in cached(name, lambda: arcgis(f"{QLD}/{layer}", fields="zone_type,zone_name")):
        p = f["properties"]
        add("QLD", park, p.get("zone_type"), "Qld Gov", f.get("geometry"))

# NSW
for f in cached("nsw_zones.json", lambda: arcgis(
        "https://spatial.industry.nsw.gov.au/arcgis/rest/services/Fisheries_Portal/NSW_Marine_Protected_Areas/MapServer/0",
        fields="NAME,TYPE,ZONE_TYPE")):
    p = f["properties"]
    zone = p.get("ZONE_TYPE") or p.get("TYPE")
    add("NSW", p.get("NAME"), zone, "NSW DPI", f.get("geometry"))


# South Australia
def sa_fetch():
    z = zipfile.ZipFile(io.BytesIO(get("https://www.waterconnect.sa.gov.au/Content/Downloads/DEWNR/CONSERVATION_StateMarineParkNW_Zoning_geojson.zip", raw=True)))
    name = next(n for n in z.namelist() if n.lower().endswith((".geojson", ".json")))
    return json.loads(z.read(name))["features"]


def season(text):
    """'1 May to 31 October (inclusive)' -> ('05-01', '10-31'), or None."""
    m = re.match(r"(?i)\s*(\d{1,2}) (\w+) to (\d{1,2}) (\w+)", text or "")
    if not m or m.group(2).lower() not in MONTHS or m.group(4).lower() not in MONTHS:
        return None
    return (f"{MONTHS[m.group(2).lower()]:02d}-{int(m.group(1)):02d}",
            f"{MONTHS[m.group(4).lower()]:02d}-{int(m.group(3)):02d}")


sa = cached("sa_zones.json", sa_fetch)
for f in sa:
    p = {k.upper(): v for k, v in f["properties"].items()}
    code = p.get("ZONE_TYPE") or ""
    zone = SA_CODES.get(code, code)
    park = (p.get("RESNAME") or "") + " Marine Park"
    if p.get("ZONE_TIME") and p["ZONE_TIME"] != "All Year" and zone:
        zone += f" ({p['ZONE_TIME']})"
        s = season(p["ZONE_TIME"])
        if s:
            SEASON[("SA", park, zone)] = s
        else:
            warn(f"SA zone time not understood: {p['ZONE_TIME']}")
    add("SA", park, zone, "SA DEW", f.get("geometry"))

# WA: fishing prohibition orders (no-take), and park outlines from CAPAD (general)
WA = "https://public-services.slip.wa.gov.au/public/rest/services/SLIP_Public_Services/DPIRD_Fisheries_Guide/MapServer"
layers = cached("wa_layers.json", lambda: get(WA, {"f": "json"})["layers"])
# Some layer names are misspelt at the source ("Prohibiton"); group layers hold no areas.
wa_layers = [l for l in layers if re.match(r"(?i)^prohibit\w* on (recreational )?fishing \(", l["name"])
             and l.get("type") != "Group Layer" and not l.get("subLayerIds")]

# Rottnest Island order 2007, cl. 3: no fishing by any means in a protected area, except the
# permitted areas and means in Schedules 1-3. Only West End Demersal allows fishing from a boat
# (trolling for pelagic species), so it is the one "limited" area; the rest are no-take for boats.
WA_NOTES = {
    "Green Island Protected Area": "Green Island Protected Area (line fishing from the jetty only)",
    "Armstrong Protected Area": "Armstrong Protected Area (shore line fishing at two spots only)",
    "West End Demersal Protected Area": "West End Demersal Protected Area (shore spot and pelagic trolling only)",
}


def wa_zone(p, single, layer_name):
    """(zone name, class) for one area of a WA prohibition order, or None to leave it to the park
    outline. Only closed-waters orders count (not gear or species rules), and within a marine park
    order only the sanctuary areas are no-take: recreation, special purpose and conservation areas
    have their own limits, and general use areas and whole-park outlines are left out."""
    if not (p.get("order_type") or "").startswith("S 43 Prohibition 1"):
        return None
    legal, desc = (p.get("legal") or "").strip(), (p.get("descript") or "").strip()
    text = (legal + " " + desc).lower()
    if "permitted area" in desc.lower():
        return None   # a small exception spot inside a protected area, not a zone of its own
    name = desc if desc and not desc.lower().startswith(("schedule", "a person", "all waters")) else ""
    if not name:
        # "Schedule 4 - Parker Point Protected Area": the area's name is in the schedule title.
        m = re.match(r"(?i)schedule \d+\w*\s*-\s*(.+?\sprotected area)\s*$", legal)
        if m:
            name = m.group(1)
    if "sanctuary" in text:
        return name or "Sanctuary Area", "nt"
    if single:
        return name or "Closed waters", "nt"   # a whole closed area (Hamelin Pool, Bernier Island, jetties)
    if "protected area" in text and "general use" not in text and "prohibition on fishing" in layer_name.lower():
        label = name or "Protected Area"
        return WA_NOTES.get(label, label), ("lim" if "demersal" in label.lower() else "nt")
    for key, label in (("recreation area", "Recreation Area"), ("special purpose", "Special Purpose Area"),
                       ("conservation area", "Conservation Area"), ("consevation area", "Conservation Area")):
        if key in text and "general use" not in text:
            return (name or label), "lim"
    return None


def same_shape(a, b):
    """True when two areas are the same polygon published twice."""
    try:
        return a.symmetric_difference(b).area < 1e-10
    except Exception:
        return a.equals(b)


seen = {}   # zone name -> geometries already added (some orders are published twice)
for l in wa_layers:
    fs = cached(f"wa_{l['id']}.json", lambda: arcgis(f"{WA}/{l['id']}"))
    if not fs:
        warn(f"WA layer {l['id']} '{l['name']}' has no areas at the source: its closures are not shown")
        continue
    m = re.search(r"\(([^)]*)\)", l["name"])
    park = m.group(1) if m else "WA marine reserve"
    for f in fs:
        z = wa_zone(f["properties"], len(fs) == 1, l["name"])
        if not z or not f.get("geometry"):
            continue
        g = make_valid(shape(f["geometry"]))
        if any(same_shape(g, h) for h in seen.get(z[0], [])):
            continue
        seen.setdefault(z[0], []).append(g)
        add("WA", park, z[0], "WA DPIRD", f["geometry"], cls=z[1])

# Tasmania's marine reserves, with the no-take and restricted-take parts kept apart.
LIST = "https://services.thelist.tas.gov.au/arcgis/rest/services/Public/CadastreAndAdministrative/MapServer/18"
tas_list = cached("tas_marine_reserves.json", lambda: arcgis(LIST))
TAS_NAMES = {"southwest national park": "Port Davey / Bathurst Harbour"}   # as NRE names the reserve
tas_list_names = set()
for f in tas_list:
    p = f["properties"]
    comment = (p.get("COMMENTS") or "").lower()
    raw_name = (p.get("NAME") or "").strip()
    name = TAS_NAMES.get(raw_name.lower()) or re.sub(r"(?i)\s+(marine nature reserve|national park)$", "", raw_name)
    tas_list_names.add(name.lower())
    if "no take" in comment:
        add("TAS", name, "Marine Reserve: No Take Zone", "TAS LIST", f.get("geometry"), cls="nt")
    elif "restricted take" in comment:
        add("TAS", name, "Marine Reserve: Restricted Take Zone", "TAS LIST", f.get("geometry"), cls="lim")
    # "Unzoned for fishing" parts are left to the usual rules.

wa_dpird = unary_union([r[5] for r in rows if r[0] == "WA"]) if any(r[0] == "WA" for r in rows) else None
capad = json.load(open(os.path.join(RAW, "capad_marine.geojson")))["features"]
# DBCA reports a WA marine park's sanctuary zones as IUCN Ia. They are used for parks DPIRD
# publishes no order for (Barrow Island, Montebello Islands); parks with an order keep DPIRD's areas.
wa_ia = {}
for f in capad:
    p = f["properties"]
    if p.get("STATE") == "WA" and p.get("TYPE") == "Marine Park" and p.get("IUCN") == "Ia" and f.get("geometry"):
        wa_ia.setdefault(p.get("NAME") or "", []).append(make_valid(shape(f["geometry"])))
wa_sanctuary_parks = set()
for name, gs in wa_ia.items():
    g = unary_union(gs)
    if wa_dpird is None or g.intersection(wa_dpird).area < 0.5 * g.area:
        wa_sanctuary_parks.add(name)
for f in capad:
    p = f["properties"]
    st, kind, iucn, name = p.get("STATE"), (p.get("TYPE") or ""), (p.get("IUCN") or ""), (p.get("NAME") or "")
    if st == "WA":
        if kind == "Marine Park" and iucn == "Ia" and name in wa_sanctuary_parks:
            add("WA", name, "Sanctuary Zone", "CAPAD", f.get("geometry"), cls="nt")
        else:
            add("WA", name, kind, "CAPAD", f.get("geometry"), cls="gen")
    elif st == "VIC":
        # Victoria's marine national parks and marine sanctuaries are no-take throughout.
        cls = "nt" if kind in ("Marine National Park", "Marine Sanctuary") else "gen"
        add("VIC", name, kind, "CAPAD", f.get("geometry"), cls=cls)
    elif st == "TAS":
        # Reserves the LIST zones in detail come from the LIST (Kent Group's restricted zone is
        # not no-take). Otherwise marine nature reserves are no-take.
        if name.lower() in tas_list_names:
            continue
        cls = "nt" if kind == "Marine Nature Reserve" or (
            kind in ("National Park", "Nature Reserve") and iucn in ("Ia", "Ib", "II")) else "gen"
        add("TAS", name, kind, "CAPAD", f.get("geometry"), cls=cls)
    elif st == "NT":
        add("NT", name, kind, "CAPAD", f.get("geometry"), cls="gen")


# Water of other zones (same state and source): a hole in a no-take or limited zone that another
# zone covers is that zone's water, not land, so it is kept whatever its size.
by_src = {}
for st, park, zone, cls, src, g in rows:
    by_src.setdefault((st, src), []).append((park, zone, cls, g))


def other_water(st, src, park, zone):
    return [g for p, z, c, g in by_src.get((st, src), []) if not (p == park and z == zone)] or None


def tidy(g, cls, others=None):
    # No-take edges are kept to about 11 m, limited zones about 33 m, general use about 170 m.
    tol = 0.0001 if cls == "nt" else 0.0003 if cls == "lim" else 0.0015
    hole = 0.00003 if cls != "gen" else 0.001
    # Only specks left by simplifying are dropped from no-take and limited zones (1e-9 sq deg is
    # about 10 m2); small sanctuaries such as Busselton Jetty and Shiprock stay.
    part = 1e-9 if cls != "gen" else 0.000002
    g = make_valid(g.buffer(0)).simplify(tol, preserve_topology=True)
    tree = STRtree(others) if others else None
    out = []
    for p in getattr(g, "geoms", [g]):
        if p.geom_type == "MultiPolygon":
            ps = list(p.geoms)
        elif p.geom_type == "Polygon":
            ps = [p]
        else:
            continue
        for q in ps:
            if q.area < part:
                continue
            keep = []
            for r in q.interiors:
                hp = Polygon(r)
                if hp.area >= hole:
                    keep.append(r)
                elif tree is not None and hp.area > 1e-9:
                    cover = sum(others[i].intersection(hp).area for i in tree.query(hp))
                    if cover > 0.5 * hp.area:
                        keep.append(r)
            out.append(Polygon(q.exterior, keep))
    if not out:
        return None
    return MultiPolygon(out) if len(out) > 1 else out[0]


def rounded(geo):
    def r(c):
        return [round(c[0], 5), round(c[1], 5)] if isinstance(c[0], (int, float)) else [r(x) for x in c]
    return {"type": geo["type"], "coordinates": r(geo["coordinates"])}


groups = {}
for st, park, zone, cls, src, g in rows:
    groups.setdefault((st, park, zone, cls, src), []).append(g)

features, report, lost = [], {}, []
for (st, park, zone, cls, src), gs in groups.items():
    others = other_water(st, src, park, zone) if cls != "gen" else None
    g = tidy(unary_union(gs), cls, others)
    if g is None:
        lost.append((st, park, zone, cls, src))
        continue
    geo = rounded(mapping(g))
    # Rings must keep 4+ points after rounding, or MapLibre drops the whole file.
    if geo["type"] == "Polygon":
        geo["coordinates"] = [ring for ring in geo["coordinates"] if len(ring) >= 4]
        if not geo["coordinates"]:
            lost.append((st, park, zone, cls, src))
            continue
    else:
        geo["coordinates"] = [[ring for ring in poly if len(ring) >= 4] for poly in geo["coordinates"]]
        geo["coordinates"] = [poly for poly in geo["coordinates"] if poly]
        if not geo["coordinates"]:
            lost.append((st, park, zone, cls, src))
            continue
    props = {"n": park, "z": zone, "c": cls, "s": st, "src": src}
    if (st, park, zone) in SEASON:
        # The months the zone applies, as MM-DD in local time; a range can wrap past the new year.
        props["from"], props["to"] = SEASON[(st, park, zone)]
    features.append({"type": "Feature", "geometry": geo, "properties": props})
    report.setdefault(st, {}).setdefault(cls, 0)
    report[st][cls] += 1

if any(k[3] == "nt" for k in lost):
    sys.exit("No-take zones lost in tidying: " + "; ".join(str(k) for k in lost if k[3] == "nt"))

# Regression checks at places that went wrong before (class of the strictest zone there).
CHECKS = [
    ("Kingston Reef, Rottnest", -31.9887, 115.555, "nt"),
    ("Parker Point, Rottnest", -32.0268, 115.5235, "nt"),
    ("West End Demersal, Rottnest", -32.0254, 115.447, "lim"),
    ("Busselton Jetty", -33.6296, 115.3385, "nt"),
    ("Shiprock", -34.06916, 151.13006, "nt"),
    ("Tinderbox", -43.0454, 147.3442, "nt"),
    ("Kent Group restricted take zone", -39.4726, 147.3921, "lim"),
    ("Barrow Island Marine Park", -20.75849, 115.32349, "nt"),
    ("Port Stephens special purpose zone", -32.7038915, 151.996758, "lim"),
]
RANK = {"gen": 1, "lim": 2, "nt": 3}
shapes = [shape(f["geometry"]) for f in features]
check_tree = STRtree(shapes)
failed = []
for name, lat, lng, want in CHECKS:
    pt = Point(lng, lat)
    got = max((features[i]["properties"]["c"] for i in check_tree.query(pt) if shapes[i].covers(pt)),
              key=lambda c: RANK[c], default="none")
    if got != want:
        failed.append(f"{name}: {got}, expected {want}")
if failed:
    sys.exit("Zone checks failed: " + "; ".join(failed))

order = {"gen": 0, "lim": 1, "nt": 2}
features.sort(key=lambda f: order[f["properties"]["c"]])
path = os.path.join(OUT, "zones.geojson")
json.dump({"type": "FeatureCollection", "features": features}, open(path, "w"), separators=(",", ":"))
lines = [f"zones.geojson: {len(features)} features, {os.path.getsize(path) / 1e6:.2f} MB",
         f"built {datetime.date.today().isoformat()} from the cached sources in raw/"]
for st in sorted(report):
    lines.append(f"  {st}: " + ", ".join(f"{k} {v}" for k, v in sorted(report[st].items())))
if lost:
    lines.append("zones too small to keep: " + "; ".join(f"{k[0]} {k[1]} / {k[2]} ({k[3]})" for k in lost))
lines += [f"warning: {w}" for w in WARNINGS]
names = sorted({(f['properties']['src'], f['properties']['z'], f['properties']['c']) for f in features})
lines.append("zone types and their class:")
lines += [f"  {s:9} {c:4} {z}" for s, z, c in names]
open(os.path.join(OUT, "zones_report.txt"), "w", encoding="utf-8").write("\n".join(lines) + "\n")
print("\n".join(lines[:14]))
