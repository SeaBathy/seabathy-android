"""Downloads CAPAD 2024 marine protected areas and zones (DCCEEW, CC BY 4.0) as GeoJSON pages.

    python -I tools/zones/fetch_capad.py --raw <download cache folder>

Writes capad_marine.geojson into the --raw folder, for build_zones.py and build.py.
"""
import argparse, json, urllib.request, urllib.parse, os
ap = argparse.ArgumentParser()
ap.add_argument("--raw", default="raw", help="download cache folder")
RAW = ap.parse_args().raw
U = "https://gis.environment.gov.au/gispubmap/rest/services/ogc_services/CAPAD/FeatureServer/1/query"
os.makedirs(RAW, exist_ok=True)
feats = []
offset = 0
while True:
    q = urllib.parse.urlencode({
        "where": "1=1", "outFields": "NAME,TYPE,IUCN,STATE,AUTHORITY,ZONE_TYPE,PA_ID,PA_PID",
        "outSR": "4326", "maxAllowableOffset": "0.0002", "geometryPrecision": "5",
        "resultOffset": offset, "resultRecordCount": 500, "f": "geojson"})
    req = urllib.request.Request(U + "?" + q, headers={"User-Agent": "SeaBathy data build"})
    d = json.load(urllib.request.urlopen(req, timeout=180))
    if "error" in d or "features" not in d:
        raise SystemExit(f"CAPAD query failed: {d.get('error')}")
    page = d["features"]
    feats += page
    print("got", len(feats))
    if len(page) < 500:
        break
    offset += 500
json.dump({"type": "FeatureCollection", "features": feats}, open(os.path.join(RAW, "capad_marine.geojson"), "w"))
