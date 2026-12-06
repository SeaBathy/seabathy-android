"""Compact copies of marks.geojson and lines.geojson for bundling in the apps.

Rounds positions to 5 decimals (about 1 m), simplifies lines and areas to about 15 m,
keeps only the properties the apps show, and adds a short 'label' for the info popup.
Pipelines and cables are left out (taken out of the apps in 1.5.2).

    python -I tools/navmarks/export_app.py --work <folder build.py wrote to> --out <output folder>
"""
import argparse, json, os

ap = argparse.ArgumentParser()
ap.add_argument('--work', default='.', help='folder holding marks.geojson and lines.geojson')
ap.add_argument('--out', default='app_data', help='output folder')
ARGS = ap.parse_args()
HERE = ARGS.work
OUT = ARGS.out
os.makedirs(OUT, exist_ok=True)
TOL = 0.00015  # degrees, about 15 m

LABEL = {'port': 'Port lateral', 'stbd': 'Starboard lateral', 'pref_port': 'Preferred channel (port)',
         'pref_stbd': 'Preferred channel (starboard)', 'card_n': 'North cardinal', 'card_e': 'East cardinal',
         'card_s': 'South cardinal', 'card_w': 'West cardinal', 'isolated': 'Isolated danger', 'safe': 'Safe water',
         'special': 'Special mark', 'lead': 'Lead mark', 'light': 'Light', 'lighthouse': 'Lighthouse',
         'mooring': 'Mooring', 'sign': 'Boating sign', 'wreck': 'Wreck', 'ais': 'AIS mark', 'other': 'Mark'}


def rdp(pts, tol):
    if len(pts) < 3: return pts
    keep = [False] * len(pts); keep[0] = keep[-1] = True
    stack = [(0, len(pts) - 1)]
    while stack:
        a, b = stack.pop()
        (x1, y1), (x2, y2) = pts[a], pts[b]
        dx, dy = x2 - x1, y2 - y1; n2 = dx * dx + dy * dy
        best, idx = 0.0, -1
        for i in range(a + 1, b):
            x, y = pts[i]
            if n2 == 0: d = (x - x1) ** 2 + (y - y1) ** 2
            else:
                t = max(0, min(1, ((x - x1) * dx + (y - y1) * dy) / n2))
                d = (x - x1 - t * dx) ** 2 + (y - y1 - t * dy) ** 2
            if d > best: best, idx = d, i
        if best > tol * tol:
            keep[idx] = True; stack += [(a, idx), (idx, b)]
    return [p for p, k in zip(pts, keep) if k]


def r(p): return [round(p[0], 5), round(p[1], 5)]


def ring(l):
    """A simplified ring, or None when it collapses: a polygon ring needs 4 points (first = last),
    and MapLibre rejects the whole file if any ring has fewer."""
    pts = [r(p) for p in rdp(l, TOL)]
    if len(pts) < 4:
        pts = [r(p) for p in l]  # too small to simplify: keep it as drawn
    if pts and pts[0] != pts[-1]:
        pts.append(pts[0])
    return pts if len(pts) >= 4 else None


def polygon(rings):
    out = [x for x in (ring(l) for l in rings) if x]
    # No outer ring left: the whole shape goes.
    return out if rings and ring(rings[0]) else None


def simplify(g):
    t, c = g['type'], g['coordinates']
    if t == 'LineString': return {'type': t, 'coordinates': [r(p) for p in rdp(c, TOL)]}
    if t == 'MultiLineString': return {'type': t, 'coordinates': [[r(p) for p in rdp(l, TOL)] for l in c]}
    if t == 'Polygon':
        p = polygon(c)
        return {'type': t, 'coordinates': p} if p else None
    if t == 'MultiPolygon':
        ps = [x for x in (polygon(poly) for poly in c) if x]
        return {'type': t, 'coordinates': ps} if ps else None
    return g


marks = []
for f in json.load(open(os.path.join(HERE, 'marks.geojson')))['features']:
    p = f['properties']
    if p['cat'] == 'sign': continue
    label = LABEL.get(p['cat'], 'Mark') + ('' if p['struct'] in ('other', 'light', 'virtual') else f" {p['struct']}") + (', lit' if p['lit'] else '')
    q = {'icon': f"{p['cat']}|{p['struct']}", 'label': label, 'src': p['src']}
    if p.get('name') and p['name'] != 'null': q['name'] = p['name']
    marks.append({'type': 'Feature', 'geometry': {'type': 'Point', 'coordinates': r(f['geometry']['coordinates'])}, 'properties': q})

lines = []
for f in json.load(open(os.path.join(HERE, 'lines.geojson')))['features']:
    p = f['properties']
    if p['kind'] in ('pipeline', 'cable'):
        continue
    q = {'kind': p['kind'], 'src': p.get('src') or ('ACMA' if p['kind'] == 'cable' else '')}
    if p.get('name'): q['name'] = p['name']
    g = simplify(f['geometry'])
    if g is None:
        continue
    lines.append({'type': 'Feature', 'geometry': g, 'properties': q})

for name, feats in (('navmarks.geojson', marks), ('navlines.geojson', lines)):
    path = os.path.join(OUT, name)
    json.dump({'type': 'FeatureCollection', 'features': feats}, open(path, 'w', encoding='utf-8'), separators=(',', ':'), ensure_ascii=False)
    print(name, len(feats), round(os.path.getsize(path) / 1e6, 2), 'MB')
print('icons:', sorted({m['properties']['icon'] for m in marks}))
