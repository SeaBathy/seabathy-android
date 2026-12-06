"""Merge Australian navigation-aid datasets into one GeoJSON with common categories.

    python -I tools/navmarks/build.py --raw <download folder> --out <work folder>
    python -I tools/navmarks/export_app.py --work <work folder> --out <output folder>

Needs pyproj. The --raw folder holds the source downloads under the file names read below
(each source and its licence is listed in DATA_ATTRIBUTION.md). Writes marks.geojson and
lines.geojson into --out; export_app.py turns them into the bundled navmarks.geojson and
navlines.geojson (app/src/main/assets/navmarks/).

cat:    port, stbd, card_n, card_e, card_s, card_w, isolated, safe, special, pref_port, pref_stbd,
        lead, light, lighthouse, mooring, sign, wreck, ais, other
struct: buoy, beacon, light, virtual, other
"""
import argparse, json, re, os
from pyproj import Transformer

ap = argparse.ArgumentParser()
ap.add_argument('--raw', default='raw', help='source download folder')
ap.add_argument('--out', default='.', help='where marks.geojson and lines.geojson go')
ARGS = ap.parse_args()
RAW = ARGS.raw
os.makedirs(ARGS.out, exist_ok=True)
# Sources whose licence isn't stated yet (Victorian eMapWater service, Queensland Parks moorings):
# only in the preview map, not in the apps, until confirmed. Set NAVMARKS_UNCONFIRMED=1 to include.
UNCONFIRMED = os.environ.get('NAVMARKS_UNCONFIRMED') == '1'
out = []

def add(lon, lat, src, cat, struct, lit=False, name=None):
    out.append({'type': 'Feature', 'geometry': {'type': 'Point', 'coordinates': [round(lon, 6), round(lat, 6)]},
                'properties': {'src': src, 'cat': cat, 'struct': struct, 'lit': lit, 'name': name}})

# ---------- NSW: numeric symbol codes (decoded from the NSW Maritime symbol set) ----------
CARD_GROUPS = (12, 22, 32, 42, 43, 44, 45, 46, 52, 53, 54, 55, 56, 61)
CARD = {1: 'card_n', 2: 'card_s', 3: 'card_e', 4: 'card_w', 5: 'isolated', 6: 'special', 7: 'safe'}
STBD = {101, 102, 202, 301, 302, 401, 402, 403, 404, 501, 502, 503, 504, 601, 603, 606}
PORT = {111, 112, 212, 311, 312, 411, 412, 413, 414, 511, 512, 513, 514, 602, 604, 607}
SPECIAL = {316, 470, 471, 472, 473, 474, 475, 476, 485, 493, 571, 572, 573, 574, 575, 576, 605, 608}
LEAD = {113, 114, 151, 152, 153, 251, 252, 253} | set(range(351, 363)) | {631, 632, 641}

def nsw_code(t):
    if t in STBD: cat = 'stbd'
    elif t in PORT: cat = 'port'
    elif t in (468, 568): cat = 'pref_stbd'
    elif t in (469, 569): cat = 'pref_port'
    elif t // 10 in CARD_GROUPS and t % 10 in CARD: cat = CARD[t % 10]
    elif t in SPECIAL: cat = 'special'
    elif t in LEAD: cat = 'lead'
    elif t in (315, 317, 341, 342): cat = 'light'
    elif 481 <= t <= 492 or t in (581, 582, 609, 610): cat = 'mooring'
    elif 700 <= t < 800: cat = 'sign'
    else: cat = 'other'
    if 300 <= t < 400: struct, lit = 'beacon', True
    elif 100 <= t < 300 or 600 <= t < 700: struct, lit = 'beacon', False
    elif 400 <= t < 500: struct, lit = 'buoy', False
    elif 500 <= t < 600: struct, lit = 'buoy', True
    else: struct, lit = 'other', False
    if cat == 'light': struct = 'light'
    return cat, struct, lit

tr = Transformer.from_crs('EPSG:8058', 'EPSG:4326', always_xy=True)  # GDA2020 / NSW Lambert
for f in json.load(open(os.path.join(RAW, 'nsw.json'), encoding='utf-8')):
    t = f.get('TYPE')
    if t is None or t >= 800: continue  # 8xx/9xx are facilities (ramps, fuel, toilets), not marks
    x, y = f['json_geometry']['coordinates']
    lon, lat = tr.transform(x, y)
    cat, struct, lit = nsw_code(t)
    add(lon, lat, 'NSW', cat, struct, lit, f.get('ASSET_OWNER'))

# ---------- WA: text descriptions ----------
def from_text(d):
    s = d.lower()
    lit = ' lit' in s and 'unlit' not in s or 'light' in s
    if s.startswith('ais virtual'): struct = 'virtual'
    elif 'buoy' in s: struct = 'buoy'
    elif 'beacon' in s: struct = 'beacon'
    elif 'light' in s: struct = 'light'
    else: struct = 'other'
    if 'cardinal north' in s: cat = 'card_n'
    elif 'cardinal east' in s: cat = 'card_e'
    elif 'cardinal south' in s: cat = 'card_s'
    elif 'cardinal west' in s: cat = 'card_w'
    elif 'isolated' in s: cat = 'isolated'
    elif 'mid channel' in s or 'mid-channel' in s or 'safe water' in s: cat = 'safe'
    elif 'special' in s: cat = 'special'
    elif 'starboard' in s: cat = 'stbd'
    elif 'port' in s and 'virtual port' not in s or s.endswith('virtual port'): cat = 'port'
    elif 'lead' in s: cat = 'lead'
    elif 'lighthouse' in s: cat, struct = 'lighthouse', 'light'
    elif 'major light' in s or 'minor light' in s: cat, struct = 'light', 'light'
    elif 'yacht' in s or 'mooring' in s: cat = 'mooring'
    elif s.startswith('ais'): cat = 'ais'
    else: cat = 'other'
    return cat, struct, lit

for f in json.load(open(os.path.join(RAW, 'wa.json')))['features']:
    p = f['properties']
    if not f.get('geometry') or (p.get('status') or '').upper() not in ('EXISTING', 'DAMAGED', ''): continue
    fd = p.get('functiondesc') or ''
    if fd in ('AIS on Buoy', 'AIS on Beacon', 'AIS Transmitter'): continue  # same spot as a physical mark
    cat, struct, lit = from_text(fd)
    if cat == 'other':  # side often only in the name, e.g. "No14 Port Beacon"
        nm = (p.get('navaiddesc') or '').lower()
        if re.search(r'(starboard|stbd)', nm): cat = 'stbd'
        elif re.search(r'(^|[^a-z])port (beacon|buoy|mark|lateral|pile)', nm): cat = 'port'
    lon, lat = f['geometry']['coordinates'][:2]
    add(lon, lat, 'WA', cat, struct, lit, p.get('navaiddesc'))

# ---------- VIC: beacon / buoy / wreck only (no port/starboard in the data) ----------
for f in json.load(open(os.path.join(RAW, 'vic.json')))['features']:
    p = f['properties']; code = p['feature_type_code']
    if code == 'rock_bare': continue
    lon, lat = f['geometry']['coordinates'][:2]
    if code == 'wreck': add(lon, lat, 'VIC', 'wreck', 'other', False, p.get('name'))
    else: add(lon, lat, 'VIC', 'other', code, p.get('lighted') is not None, p.get('name'))

# ---------- VIC port and waterway marks (typed), boat moorings, channels, anchorages ----------
def vicl(i): return json.load(open(os.path.join(RAW, f'vic_{i}.json'), encoding='utf-8', errors='replace'))['features'] if UNCONFIRMED else []
GIPPS = {'MARK_PORT': 'port', 'MARK_STARBOARD': 'stbd', 'MARK_NORTH': 'card_n', 'MARK_EAST': 'card_e', 'MARK_SOUTH': 'card_s',
         'MARK_WEST': 'card_w', 'MARK_ISOLATED_DANGER': 'isolated', 'MARK_SPECIAL': 'special', 'MARK_SPEED': 'sign', 'MARK_NO_BOATING': 'sign'}
for f in vicl(5):
    p = f['properties']; lon, lat = f['geometry']['coordinates'][:2]
    add(lon, lat, 'VIC ports', GIPPS.get(p.get('OBJ_TYPE'), 'other'), 'beacon', p.get('LIT_Y_N') == 'Y', f"{p.get('INLET')}: {p.get('LOCATION')}")
PPB = {'rdstar': 'port', 'grstar': 'stbd', 'ywstar': 'special', 'bustar': 'light', 'whstar': 'light', 'bystar': 'card_n',
       'bybstar': 'card_e', 'ybstar': 'card_s', 'ybystar': 'card_w', 'tower': 'lighthouse'}
for f in vicl(6):
    p = f['properties']; lon, lat = f['geometry']['coordinates'][:2]
    cat = PPB.get(p.get('SYMBOL_TYPE'), 'other')
    add(lon, lat, 'VIC ports', cat, 'light' if cat in ('light', 'lighthouse') else 'beacon', p.get('SYMBOL_TYPE', '').endswith('star'), (p.get('FEATURE_NL') or '').title() or None)
for f in vicl(7):
    p = f['properties']; lon, lat = f['geometry']['coordinates'][:2]
    d = (p.get('DETAILS') or '').lower(); ch = (p.get('CHARACTERICS') or '').upper()
    cat = ('card_n' if 'north cardinal' in d else 'card_s' if 'south cardinal' in d else 'card_e' if 'east cardinal' in d else
           'card_w' if 'west cardinal' in d else 'port' if re.search(r'\.R\b|^R\b|\bR\s', ch) else 'stbd' if re.search(r'\.G\b|\bG\s', ch) else
           'special' if re.search(r'\.Y\b', ch) else 'other')
    add(lon, lat, 'VIC ports', cat, 'virtual' if 'Virtual' in (p.get('MATERIAL_DATE') or '') else 'beacon', True, p.get('DESCRIPTION'))
for f in vicl(8):
    p = f['properties']; lon, lat = f['geometry']['coordinates'][:2]
    if p.get('RefName') in ('Anchorage', 'Alternate Pilot Boarding Ground'): continue
    add(lon, lat, 'VIC ports', 'other', 'beacon', False, f"Western Port {p.get('RefName')}")
for f in vicl(2):
    p = f['properties']; lon, lat = f['geometry']['coordinates'][:2]
    add(lon, lat, 'VIC moorings', 'mooring', 'buoy', False, f"{p.get('NAME')}: {p.get('TYPE')}")
vic_areas = []
for f in vicl(9):
    vic_areas.append({'type': 'Feature', 'geometry': f['geometry'], 'properties': {'kind': 'area_channel', 'name': f"{f['properties'].get('NAME')} ({f['properties'].get('MAINTAINED_DEPTH')})", 'src': 'VIC'}})
for f in vicl(10):
    vic_areas.append({'type': 'Feature', 'geometry': f['geometry'], 'properties': {'kind': 'area_anchorage', 'name': f['properties'].get('DESCRIPTIO'), 'src': 'VIC'}})

# ---------- AMSA: Commonwealth lights and marks (names only) ----------
for f in json.load(open(os.path.join(RAW, 'amsa.json')))['features']:
    p = f['properties']
    add(p['longdec'], p['latdec'], 'AMSA', 'light', 'light', True, (p.get('descriptio') or '').title())

# ---------- QLD: lighthouses only for now (MSQ marks need a manual download) ----------
for f in json.load(open(os.path.join(RAW, 'qld.json')))['features']:
    p = f['properties']
    if p.get('operational_status') == 'Non Operational': continue
    lon, lat = f['geometry']['coordinates'][:2]
    add(lon, lat, 'QLD', 'lighthouse', 'light', True, p.get('name'))

# ---------- moorings ----------
for f in json.load(open(os.path.join(RAW, 'nsw_pubmoor.geojson')))['features']:
    p = f['properties']; lon, lat = f['geometry']['coordinates'][:2]
    add(lon, lat, 'NSW moorings', 'mooring', 'buoy', False, p.get('description'))
for f in json.load(open(os.path.join(RAW, 'wa_abrolhos.json')))['features']:
    p = f['properties']; lon, lat = f['geometry']['coordinates'][:2]
    add(lon, lat, 'WA moorings', 'mooring', 'buoy', False, f"Public mooring {p.get('mooring_number')}, {p.get('location')}")
for f in (json.load(open(os.path.join(RAW, 'qpws_20.json')))['features'] if UNCONFIRMED else []):
    p = f['properties']; lon, lat = f['geometry']['coordinates'][:2]
    add(lon, lat, 'QLD Parks moorings', 'mooring', 'buoy', False, f"Public mooring: {p.get('site_and_mooring_reference_numb') or p.get('site')}, vessels to {p.get('vessel_size')} m")
for f in (json.load(open(os.path.join(RAW, 'qpws_10.json')))['features'] if UNCONFIRMED else []):
    p = f['properties']; lon, lat = f['geometry']['coordinates'][:2]
    add(lon, lat, 'QLD Parks moorings', 'special', 'buoy', False, f"Reef protection marker (no anchoring inside): {p.get('site_rpm_label')}")
areas = list(vic_areas)
for e in json.load(open(os.path.join(RAW, 'osm_moor.json')))['elements']:
    t = e.get('tags', {}); st = t.get('seamark:type') or ('marina' if t.get('leisure') == 'marina' else None)
    name = t.get('name') or t.get('seamark:name')
    if e['type'] == 'node' and st == 'mooring' and t.get('seamark:mooring:category') in ('buoy', None):
        add(e['lon'], e['lat'], 'OpenStreetMap', 'mooring', 'buoy', False, name)
    elif e['type'] == 'way' and st in ('anchorage', 'marina', 'mooring') and len(e.get('geometry', [])) > 3:
        ring = [[g['lon'], g['lat']] for g in e['geometry']]
        if ring[0] != ring[-1]: continue
        areas.append({'type': 'Feature', 'geometry': {'type': 'Polygon', 'coordinates': [ring]},
                      'properties': {'kind': 'area_' + st, 'name': name, 'src': 'OpenStreetMap'}})

# ---------- remove duplicates: national lights that a state already lists, and exact repeats ----------
import math
def key(f, cell=0.0006):  # about 60 m
    x, y = f['geometry']['coordinates']; return (round(x / cell), round(y / cell))
state = {}
for f in out:
    if f['properties']['src'] in ('NSW', 'WA', 'VIC ports'):
        kx, ky = key(f)
        for dx in (-1, 0, 1):
            for dy in (-1, 0, 1): state[(kx + dx, ky + dy)] = True
seen, kept = set(), []
for f in out:
    p = f['properties']
    if p['src'] in ('AMSA', 'QLD', 'OpenStreetMap', 'VIC') and key(f) in state: continue
    k = (p['src'], p['cat'], p['struct'], tuple(f['geometry']['coordinates']))
    if k in seen: continue
    seen.add(k); kept.append(f)
print('removed duplicates:', len(out) - len(kept)); out = kept

# ---------- pipelines and cables ----------
lines = []
for f in json.load(open(os.path.join(RAW, 'nopta_pipe.json')))['features']:  # Commonwealth waters, live from NOPTA
    p = f['properties']
    if not f.get('geometry') or p.get('OffshoreArea') in ('Land', None): continue  # NOPTA also lists land pipelines
    lines.append({'type': 'Feature', 'geometry': f['geometry'], 'properties': {'kind': 'pipeline', 'name': p.get('PL_Name'), 'src': 'NOPTA'}})
nopta_names = {(l['properties']['name'] or '').strip().lower() for l in lines}
for i in (0, 1):  # Geoscience Australia national set: adds pipelines in state waters (inside 3 nm)
    for f in json.load(open(os.path.join(RAW, f'ga_pipe_{i}.json')))['features']:
        p = f['properties']
        if f.get('geometry') and (p.get('onshore') or '').upper() in ('N', 'B') and (p.get('feature_name') or '').strip().lower() not in nopta_names:
            lines.append({'type': 'Feature', 'geometry': f['geometry'], 'properties': {'kind': 'pipeline', 'name': p.get('feature_name'), 'src': 'Geoscience Australia'}})
# drop Geoscience Australia lines that trace a NOPTA line under another name (within about 300 m along most of their length)
def pts(g):
    c = g['coordinates']; return c if g['type'] == 'LineString' else [p for l in c for p in l]
CELL = 0.003
grid = set()
for l in lines:
    if l['properties']['src'] == 'NOPTA':
        for x, y in pts(l['geometry']):
            for dx in (-1, 0, 1):
                for dy in (-1, 0, 1): grid.add((round(x / CELL) + dx, round(y / CELL) + dy))
def dense(c, step=0.001):
    out = []
    for a, b in zip(c, c[1:]):
        n = max(1, int(max(abs(b[0] - a[0]), abs(b[1] - a[1])) / step))
        out += [(a[0] + (b[0] - a[0]) * i / n, a[1] + (b[1] - a[1]) * i / n) for i in range(n)]
    return out or c
kept = []
for l in lines:
    if l['properties']['src'] == 'Geoscience Australia':
        d = dense(pts(l['geometry']))
        if sum((round(x / CELL), round(y / CELL)) in grid for x, y in d) > 0.6 * len(d): continue
    kept.append(l)
print('pipelines traced twice, removed:', len(lines) - len(kept)); lines = kept
for fn, kind, field in (('becrc_wp2_acma_submarine_cable_locations_2021.json', 'cable', 'cable'),):
    for f in json.load(open(os.path.join(RAW, fn)))['features']:
        lines.append({'type': 'Feature', 'geometry': f['geometry'], 'properties': {'kind': kind, 'name': f['properties'].get(field)}})
lines += areas
json.dump({'type': 'FeatureCollection', 'features': lines}, open(os.path.join(ARGS.out, 'lines.geojson'), 'w'), separators=(',', ':'))
print(len(lines), 'pipelines and cables')

json.dump({'type': 'FeatureCollection', 'features': out}, open(os.path.join(ARGS.out, 'marks.geojson'), 'w'), separators=(',', ':'))
from collections import Counter
print(len(out), 'marks')
print(Counter(f['properties']['src'] for f in out))
print(Counter(f['properties']['cat'] for f in out).most_common())
print(Counter(f['properties']['struct'] for f in out).most_common())
