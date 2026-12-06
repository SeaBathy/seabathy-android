"""Builds the marine zones, reef and island names, and boat ramps layers for SeaBathy.

Sources (all open):
- Marine parks and zones: CAPAD 2024 Marine, Australian Government DCCEEW (CC BY 4.0).
  No-take = IUCN Ia or II, plus Victoria's Marine Sanctuaries (IUCN III).
- Names: Composite Gazetteer of Australia, Geoscience Australia and the states (CC BY 4.0);
  Great Barrier Reef Features, Great Barrier Reef Marine Park Authority (CC BY 4.0).
- Coast test for names: Natural Earth 10 m land and coastline (public domain).
- Boat ramps: OpenStreetMap slipways (ODbL).

    python -I tools/zones/build.py --raw <download cache folder> --out <output folder>

Downloads are cached in the --raw folder; capad_marine.geojson there comes from fetch_capad.py.
Writes places.geojson and ramps.geojson (copy them to app/src/main/assets/zones/). The zones
themselves come from build_zones.py; build_zones() here is the older CAPAD-only version, unused.
"""
import argparse
import json
import re
import os
import urllib.parse
import urllib.request

from shapely.geometry import shape, mapping, Point
from shapely.ops import unary_union
from shapely.strtree import STRtree
from shapely.validation import make_valid

ap = argparse.ArgumentParser()
ap.add_argument("--raw", default="raw", help="download cache folder")
ap.add_argument("--out", default="app_data", help="output folder")
ARGS = ap.parse_args()
RAW = ARGS.raw
OUT = ARGS.out
os.makedirs(RAW, exist_ok=True)
os.makedirs(OUT, exist_ok=True)
UA = {"User-Agent": "SeaBathy data build"}


def get_json(url, params=None, data=None):
    if params:
        url += "?" + urllib.parse.urlencode(params)
    req = urllib.request.Request(url, data=data, headers=UA)
    return json.load(urllib.request.urlopen(req, timeout=300))


def cached(name, fetch):
    path = os.path.join(RAW, name)
    if not os.path.exists(path):
        d = fetch()
        if not d or (isinstance(d, dict) and ("error" in d or not (d.get("features") or d.get("elements")))):
            raise SystemExit(f"{name}: the source returned nothing or an error")
        json.dump(d, open(path, "w"))
    return json.load(open(path))


def arcgis_all(url, where="1=1", fields="*", geometry=True, extra=None):
    feats, offset = [], 0
    while True:
        p = {"where": where, "outFields": fields, "outSR": "4326", "returnGeometry": str(geometry).lower(),
             "resultOffset": offset, "resultRecordCount": 1000, "f": "geojson"}
        p.update(extra or {})
        page = get_json(url + "/query", p).get("features", [])
        feats += page
        if len(page) < 1000:
            return {"type": "FeatureCollection", "features": feats}
        offset += 1000


# ------------------------------------------------------------------ zones

def zone_class(p):
    iucn = (p.get("IUCN") or "").strip()
    kind = (p.get("TYPE") or "").strip()
    if iucn in ("Ia", "Ib", "II") or kind == "Marine Sanctuary":
        return "nt"
    if iucn == "IV":
        return "lim"
    return "gen"


LABEL = {
    "nt": "No-take zone",
    "lim": "Limited fishing zone",
    "gen": "General use zone",
}


def build_zones():
    raw = json.load(open(os.path.join(RAW, "capad_marine.geojson")))
    groups = {}
    for f in raw["features"]:
        if not f.get("geometry"):
            continue
        p = f["properties"]
        c = zone_class(p)
        key = (p.get("STATE") or "", p.get("NAME") or "", p.get("TYPE") or "", c, p.get("IUCN") or "")
        try:
            g = make_valid(shape(f["geometry"]))
        except Exception:
            continue
        groups.setdefault(key, []).append(g)
    out = []
    for (state, name, kind, c, iucn), geoms in groups.items():
        # No-take and limited zones keep about 60 m detail; general use (fishing allowed) about 300 m.
        g = unary_union(geoms).simplify(0.0006 if c != "gen" else 0.003, preserve_topology=True)
        g = drop_small(g, hole=0.00002 if c != "gen" else 0.002, part=0.000002)
        if g.is_empty:
            continue
        geo = mapping(g)
        geo = round_coords(geo, 4)
        out.append({"type": "Feature", "geometry": geo, "properties": {
            "n": name, "t": kind, "c": c, "s": state, "i": iucn}})
    # Draw order: general under limited under no-take.
    order = {"gen": 0, "lim": 1, "nt": 2}
    out.sort(key=lambda f: order[f["properties"]["c"]])
    return out


def drop_small(g, hole, part):
    """Leaves out tiny holes (islands and rocks cut out of a zone) and specks, in square degrees."""
    from shapely.geometry import Polygon, MultiPolygon
    polys = [g] if g.geom_type == "Polygon" else [p for p in getattr(g, "geoms", []) if p.geom_type == "Polygon"]
    kept = []
    for p in polys:
        if p.area < part:
            continue
        kept.append(Polygon(p.exterior, [r for r in p.interiors if Polygon(r).area >= hole]))
    return MultiPolygon(kept) if len(kept) != 1 else kept[0]


def round_coords(geo, nd):
    def r(c):
        if isinstance(c[0], (int, float)):
            return [round(c[0], nd), round(c[1], nd)]
        return [r(x) for x in c]
    if geo["type"] == "GeometryCollection":
        polys = [round_coords(g, nd) for g in geo["geometries"] if g["type"] in ("Polygon", "MultiPolygon")]
        coords = []
        for p in polys:
            coords += [p["coordinates"]] if p["type"] == "Polygon" else p["coordinates"]
        return {"type": "MultiPolygon", "coordinates": coords}
    return {"type": geo["type"], "coordinates": r(geo["coordinates"])}


# ------------------------------------------------------------------ names

NE = "https://raw.githubusercontent.com/nvkelso/natural-earth-vector/v5.1.2/geojson/"


def nice_name(raw):
    """Gazetteer names are in capitals: 'MCDONALD ISLANDS' -> 'McDonald Islands', and
    "LE GEOGRAPHE'S ROCKS" -> "Le Geographe's Rocks"."""
    words = []
    for w in raw.strip().lower().split():
        w = w[:1].upper() + w[1:]
        w = re.sub(r"^Mc([a-z])", lambda m: "Mc" + m.group(1).upper(), w)
        w = re.sub(r"^O'([a-z])", lambda m: "O'" + m.group(1).upper(), w)
        w = re.sub(r"[-(]([a-z])", lambda m: m.group(0)[0] + m.group(1).upper(), w)
        words.append(w)
    return " ".join(words)


def build_places():
    gaz = cached("gazetteer.geojson", lambda: arcgis_all(
        "https://services.ga.gov.au/gis/rest/services/Composite_Gazetteer_of_Australia/MapServer/0",
        where="feature IN ('ISLAND','ROCK','REEF (MARINE)','SHOAL (MARINE)','BANK (MARINE)','SEAMOUNT (MARINE)')",
        fields="name,feature,authority"))
    gbr = cached("gbr_features.geojson", lambda: arcgis_all(
        "https://services-ap1.arcgis.com/8gXWSCxaJlFIfiTr/arcgis/rest/services/Great_Barrier_Reef_Features_20/FeatureServer/64",
        fields="GBR_NAME,FEAT_NAME,LABEL_ID,X_COORD,Y_COORD", geometry=False))
    land = cached("ne_land.geojson", lambda: get_json(NE + "ne_10m_land.geojson"))
    coast = cached("ne_coast.geojson", lambda: get_json(NE + "ne_10m_coastline.geojson"))
    land_geoms = [shape(f["geometry"]) for f in land["features"]]
    land_tree = STRtree(land_geoms)
    coast_geoms = [shape(f["geometry"]) for f in coast["features"]]
    coast_tree = STRtree(coast_geoms)

    def at_sea(lng, lat):
        """In the sea, or within about 3 km of the coast (islands in estuaries, rocks off a beach)."""
        pt = Point(lng, lat)
        on_land = any(land_geoms[i].contains(pt) for i in land_tree.query(pt))
        if not on_land:
            return True
        near = coast_tree.query(pt.buffer(0.03))
        return any(coast_geoms[i].distance(pt) <= 0.03 for i in near)

    kinds = {"ISLAND": "island", "ROCK": "rock", "REEF (MARINE)": "reef", "SHOAL (MARINE)": "shoal",
             "BANK (MARINE)": "bank", "SEAMOUNT (MARINE)": "seamount"}
    out = []
    seen = []
    for f in gbr["features"]:
        p = f["properties"]
        kind = (p.get("FEAT_NAME") or "").lower()
        if kind not in ("reef", "island", "cay", "rock"):
            continue
        lng, lat = p.get("X_COORD"), p.get("Y_COORD")
        if lng is None or lat is None:
            continue
        name = (p.get("GBR_NAME") or "").strip()
        label_id = (p.get("LABEL_ID") or "").strip()
        if not name or name.upper().startswith("U/N"):
            if kind != "reef" or not label_id:
                continue
            name = f"Reef {label_id}"
        out.append({"type": "Feature", "geometry": {"type": "Point", "coordinates": [round(lng, 5), round(lat, 5)]},
                    "properties": {"n": name, "k": "island" if kind == "cay" else kind, "id": label_id or None}})
        seen.append((name.lower(), lng, lat))
    for f in gaz["features"]:
        p = f["properties"]
        if not f.get("geometry"):
            continue
        lng, lat = f["geometry"]["coordinates"][:2]
        name = nice_name(p.get("name") or "")
        # Australia and its nearby territories only (not the Antarctic or Heard Island), and
        # no names the source has garbled.
        if not name or "�" in name or lat < -47 or lng < 95 or not at_sea(lng, lat):
            continue
        # The Great Barrier Reef's own list wins near its reefs, and a name listed twice
        # close together is kept once.
        if any(n == name.lower() and abs(x - lng) < 0.03 and abs(y - lat) < 0.03 for n, x, y in seen):
            continue
        seen.append((name.lower(), lng, lat))
        out.append({"type": "Feature", "geometry": {"type": "Point", "coordinates": [round(lng, 5), round(lat, 5)]},
                    "properties": {"n": name, "k": kinds[p["feature"]]}})
    return out


# ------------------------------------------------------------------ ramps

def build_ramps():
    q = '[out:json][timeout:180];area["ISO3166-1"="AU"][admin_level=2]->.a;nwr["leisure"="slipway"](area.a);out center tags;'
    d = cached("osm_slipways.json", lambda: get_json("https://overpass-api.de/api/interpreter",
                                                    data=urllib.parse.urlencode({"data": q}).encode()))
    out = []
    for e in d["elements"]:
        lat = e.get("lat") or (e.get("center") or {}).get("lat")
        lng = e.get("lon") or (e.get("center") or {}).get("lon")
        if lat is None:
            continue
        t = e.get("tags", {})
        if t.get("access") in ("private", "no"):
            continue
        props = {"n": t.get("name") or ""}
        if t.get("fee") == "yes":
            props["fee"] = 1
        out.append({"type": "Feature", "geometry": {"type": "Point", "coordinates": [round(lng, 5), round(lat, 5)]},
                    "properties": props})
    return out


def write(name, feats):
    path = os.path.join(OUT, name)
    json.dump({"type": "FeatureCollection", "features": feats}, open(path, "w"), separators=(",", ":"))
    print(f"{name}: {len(feats)} features, {os.path.getsize(path) / 1e6:.2f} MB")


if __name__ == "__main__":
    # Zones now come from build_zones.py (official zoning by zone name).
    write("places.geojson", build_places())
    write("ramps.geojson", build_ramps())
