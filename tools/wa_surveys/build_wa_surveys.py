#!/usr/bin/env python3
"""Adds WA's Department of Transport's public seabed surveys to the app's extra survey list.

    python tools/wa_surveys/build_wa_surveys.py WORKDIR [--today 2026-12-23] [--seconds 50]

Needs numpy and h5py. Reads the public index behind the department's WA Bathymetry Portal, then a
little of each survey's BAG file (its header and one row in about every 30 to 100 m), and writes the
entries with kind "bag" in app/src/main/assets/bathypicker/extra_surveys.json. What it has read is
kept in WORKDIR, so it can be run again: --seconds stops the reading early and says what is left.

A survey is listed when all of these hold:
  - it is in the public layer (never the portal's "Restricted" one), not marked restricted, and
    is LiDAR or multibeam from 2023 on;
  - its depths are one plain float32 block, which is all the app can read (Bag.java);
  - for harbour soundings, newer ones listed don't already cover 70 % of it.

An entry keeps the day it was first added ("added"): the app offers newer depths by that day.
Licence: the portal gives CC BY 4.0. Depths are on the Australian Height Datum, near mean sea level.
"""
import argparse
import concurrent.futures as cf
import datetime
import io
import json
import math
import os
import re
import time
import urllib.parse
import urllib.request

import h5py
import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
EXTRAS = os.path.join(HERE, "..", "..", "app", "src", "main", "assets", "bathypicker", "extra_surveys.json")
INDEX = "https://services6.arcgis.com/67Ks15nDmWoIbK8b/arcgis/rest/services/Survey_index_linkedbagfiles/FeatureServer/0/query"
PLACES = ("https://public-services.slip.wa.gov.au/public/rest/services/SLIP_Public_Services/Marine_and_Estuaries/MapServer/12/query"
          "?where=1%3D1&outFields=locncode,loc_desc&returnGeometry=false&f=json")
HOST = "https://gis.transport.wa.gov.au/transport-wa-public/bathymetry/rasters/"
PORTAL = "WA Bathymetry Portal, Department of Transport"
CREDIT = "© State of Western Australia (Department of Transport), WA Bathymetry Portal. CC BY 4.0. Not for navigation."
AGENT = {"User-Agent": "SeaBathy-tools (+https://github.com/SeaBathy/seabathy-android)"}
WET = -0.5          # metres: water, not the beach
NODATA = 9e5
MORE_PLACES = {"HD": "Port Hedland", "CS": "Cockburn Sound", "MS": "Mangles Bay", "PL": "Port Leschenault", "KB": "Kalbarri"}


def get(url, first=None, last=None, tries=3):
    head = dict(AGENT)
    if first is not None:
        head["Range"] = f"bytes={first}-{last}"
    for k in range(tries):
        try:
            with urllib.request.urlopen(urllib.request.Request(url, headers=head), timeout=20) as r:
                return r.read(), r.headers
        except urllib.error.HTTPError:
            raise
        except Exception:
            if k == tries - 1:
                raise
            time.sleep(1 + k)


class Remote(io.RawIOBase):
    """Just enough of a file over byte ranges for h5py to read a header."""
    BLOCK = 65536

    def __init__(self, url):
        self.url, self.at, self.kept, self.reads = url, 0, {}, 0
        self.size = int(get(url, 0, 0)[1]["Content-Range"].split("/")[1])

    def readable(self):
        return True

    def seekable(self):
        return True

    def tell(self):
        return self.at

    def seek(self, to, whence=0):
        self.at = (0, self.at, self.size)[whence] + to
        return self.at

    def readinto(self, out):
        n, got = min(len(out), self.size - self.at), b""
        while len(got) < n:
            k = (self.at + len(got)) // self.BLOCK
            if k not in self.kept:
                self.reads += 1
                if self.reads > 40:
                    raise OSError("its header is spread all over the file")
                self.kept[k] = get(self.url, k * self.BLOCK, min(self.size, (k + 1) * self.BLOCK) - 1)[0]
            start = self.at + len(got) - k * self.BLOCK
            got += self.kept[k][start:start + n - len(got)]
        out[:n] = got
        self.at += n
        return n


def lonlat(east, north, zone):
    """MGA2020 to degrees (Snyder's series, to a few centimetres)."""
    east, north = np.asarray(east, float), np.asarray(north, float)
    a, f, k = 6378137.0, 1 / 298.257222101, 0.9996
    e2 = f * (2 - f)
    mu = (north - 1e7) / k / (a * (1 - e2 / 4 - 3 * e2 ** 2 / 64 - 5 * e2 ** 3 / 256))
    e1 = (1 - math.sqrt(1 - e2)) / (1 + math.sqrt(1 - e2))
    p = (mu + (3 * e1 / 2 - 27 * e1 ** 3 / 32) * np.sin(2 * mu) + (21 * e1 ** 2 / 16 - 55 * e1 ** 4 / 32) * np.sin(4 * mu)
         + 151 * e1 ** 3 / 96 * np.sin(6 * mu))
    ep = e2 / (1 - e2)
    c, t = ep * np.cos(p) ** 2, np.tan(p) ** 2
    n = a / np.sqrt(1 - e2 * np.sin(p) ** 2)
    r = a * (1 - e2) / (1 - e2 * np.sin(p) ** 2) ** 1.5
    d = (east - 5e5) / (n * k)
    lat = p - (n * np.tan(p) / r) * (d ** 2 / 2 - (5 + 3 * t + 10 * c - 4 * c * c - 9 * ep) * d ** 4 / 24)
    lon = (d - (1 + 2 * t + c) * d ** 3 / 6) / np.cos(p)
    return np.degrees(lon) + 6 * zone - 183, np.degrees(lat)


def index(work):
    path = os.path.join(work, "index.json")
    if not os.path.exists(path):
        rows, start = [], 0
        while True:
            q = dict(where="1=1", returnGeometry="false", orderByFields="OBJECTID_12", f="json", resultOffset=start, resultRecordCount=2000,
                     outFields="OBJECTID_12,BoundaryID,SurvMethod,StartDate,EndDate,LocDetail,DataRestri,Owner,Survey_download")
            page = json.loads(get(INDEX + "?" + urllib.parse.urlencode(q))[0])
            rows += [f["attributes"] for f in page["features"]]
            start += len(page["features"])
            if not page.get("exceededTransferLimit") or not page["features"]:
                break
        json.dump(rows, open(path, "w", encoding="utf-8"))
    return json.load(open(path, encoding="utf-8"))


def day(url, row):
    """The survey's last day, from the file's name (the index has slips such as the year 2053)."""
    m = re.search(r"(20[12]\d)(0[1-9]|1[0-2])([0-3]\d)", url.rsplit("/", 1)[-1])
    if m:
        return "-".join(m.groups())
    ms = row.get("EndDate") or row.get("StartDate") or 0
    return datetime.datetime.fromtimestamp(ms / 1000, datetime.timezone.utc).strftime("%Y-%m-%d")


def wanted(rows, today):
    out, seen = [], set()
    for r in rows:
        url = str(r.get("Survey_download") or "").strip()
        method = str(r.get("SurvMethod") or "").lower()
        if method not in ("lidar", "ld", "multibeam", "mb") or str(r.get("DataRestri") or "no").strip().lower() != "no":
            continue
        if not url.startswith(HOST) or not url.endswith(".bag") or url in seen or re.search(r'[ "<>\\?#&]', url):
            continue
        d = day(url, r)
        if "2023-01-01" <= d <= today:
            seen.add(url)
            out.append(dict(url=url, day=d, lidar="LiDAR" in url, where=(r.get("LocDetail") or "").strip()))
    return out


def layout(s):
    f = Remote(s["url"])
    root = h5py.File(f, "r")["BAG_root"]
    e = root["elevation"]
    text = b"".join(root["metadata"][:].tolist()).decode("latin1")
    corners = re.search(r"(\d+\.\d+),(\d+\.\d+)\s+(\d+\.\d+),(\d+\.\d+)", text)
    zone = re.search(r"GDA2020[^\"]{0,20}zone[_ ](\d\d)", text)
    if e.chunks or e.compression or e.dtype != np.dtype("<f4") or "varres_refinements" in root:
        return dict(bad="not one plain float32 block")
    if not corners or not zone:
        return dict(bad="no corners or zone in its metadata")
    x0, y0, x1, y1 = map(float, corners.groups())
    h, w = e.shape
    cx, cy = (x1 - x0) / (w - 1), (y1 - y0) / (h - 1)
    if abs(cx - cy) > 1e-6 or not 0.05 <= cx <= 50:
        return dict(bad=f"odd cells {cx} x {cy}")
    return dict(bytes=f.size, width=w, height=h, offset=e.id.get_offset(), x0=x0, y0=y0, cell=round(cx, 6), zone=int(zone.group(1)))


def sample(s, stop):
    b = s["bag"]
    n = min(200, max(2, int(b["height"] * b["cell"] / 30)))
    rows = np.unique(np.linspace(0, b["height"] - 1, n).astype(int))
    step, pitch, got = max(1, round(30 / b["cell"])), 4 * b["width"], []
    for r in rows:
        if time.time() > stop:
            return None
        at = b["offset"] + int(r) * pitch
        got.append(np.frombuffer(get(s["url"], at, at + pitch - 1)[0], "<f4")[::step])
    return rows, step, np.array(got, "f4")


def read(s, work, stop):
    """The survey's layout and a thin sample of its depths, kept in the work folder. False when out of time."""
    stem = os.path.join(work, s["url"].rsplit("/", 1)[-1])
    if not os.path.exists(stem + ".json"):
        if time.time() > stop:
            return False
        try:
            b = layout(s)
        except urllib.error.HTTPError as e:
            b = dict(bad=f"HTTP {e.code}")
        json.dump(b, open(stem + ".json", "w"))
    s["bag"] = json.load(open(stem + ".json"))
    if "bad" in s["bag"]:
        return True
    if not os.path.exists(stem + ".npz"):
        got = sample(s, stop)
        if got is None:
            return False
        np.savez_compressed(stem + ".npz", rows=got[0], step=got[1], z=got[2])
    return True


def water(s, work):
    """East, north and depth of the sampled cells that are water."""
    d, b = np.load(os.path.join(work, s["url"].rsplit("/", 1)[-1] + ".npz")), s["bag"]
    z = d["z"].astype(float)
    r, c = np.where((z < WET) & (z > -500))
    return b["x0"] + c * int(d["step"]) * b["cell"], b["y0"] + d["rows"][r] * b["cell"], z[r, c]


def cells(east, north, b):
    """Boxes in degrees over the parts with water: at most about 20 each way over the file."""
    size = max(250.0, max(b["width"], b["height"]) * b["cell"] / 20)
    out = []
    for i, j in sorted(set(zip(((east - b["x0"]) // size).astype(int).tolist(), ((north - b["y0"]) // size).astype(int).tolist()))):
        w, s = b["x0"] + i * size, b["y0"] + j * size
        lon, lat = lonlat([w, w + size, w, w + size], [s, s, s + size, s + size], b["zone"])
        out.append([round(v, 5) for v in (min(lon), min(lat), max(lon), max(lat))])
    return out


def place(s, places):
    name = s["url"].rsplit("/", 1)[-1]
    if s["lidar"]:
        return re.sub(r"^.*?_20\d{6}_|_LiDAR.*$", "", name).replace("_", " ")
    code = re.match(r"[A-Z]{2}", name)
    return places.get(code.group(0), "") if code else ""


def entry(s, work, places, today, before):
    b = s["bag"]
    east, north, _ = water(s, work)
    boxes = cells(east, north, b)
    box = [round(f(c[k] for c in boxes), 5) for k, f in ((0, min), (1, min), (2, max), (3, max))]
    ident = "wa-" + re.sub(r"[^a-z0-9]+", "-", s["url"].rsplit("/", 1)[-1][:-4].lower()).strip("-")
    where = place(s, places) or s["where"] or "WA harbour"
    month = datetime.date.fromisoformat(s["day"]).strftime("%b %Y")
    return {
        "id": ident,
        "name": f"{where} {'seabed LiDAR ' + s['day'][:4] if s['lidar'] else 'soundings ' + month} (WA Transport)"[:120],
        "kind": "bag", "year": int(s["day"][:4]), "res_m": b["cell"],
        "files": [{"url": s["url"], "bytes": b["bytes"], "crs": f"EPSG:{7800 + b['zone']}", "bbox": box, "cells": boxes,
                   "bag": {k: b[k] for k in ("width", "height", "offset", "x0", "y0", "cell")}}],
        "bbox": box, "stated_datum": "AHD", "sign": 1, "shift_m": 0.0,
        "check": {"verdict": "stated AHD, used as sea level"},
        "updated": s["day"], "added": before.get(ident, today),
        "source": PORTAL, "licence": "CC BY 4.0", "credit": CREDIT, "note": "",
    }


def newest_only(harbours, work):
    """Leaves out soundings that newer ones listed cover (70 % or more of their water, on a 30 m grid)."""
    done, out = {}, []
    for s in sorted(harbours, key=lambda s: s["day"], reverse=True):
        east, north, _ = water(s, work)
        have = done.setdefault(s["bag"]["zone"], set())
        mine = set(zip((east // 40).astype(int).tolist(), (north // 40).astype(int).tolist()))
        near = mine & have
        if mine and len(near) < 0.7 * len(mine):
            out.append(s)
            have |= {(i + a, j + b) for i, j in mine for a in (-1, 0, 1) for b in (-1, 0, 1)}
    return out


def main():
    p = argparse.ArgumentParser()
    p.add_argument("work")
    p.add_argument("--today", default=datetime.date.today().isoformat())
    p.add_argument("--seconds", type=float, default=50)
    a = p.parse_args()
    os.makedirs(a.work, exist_ok=True)
    stop = time.time() + a.seconds
    found = wanted(index(a.work), a.today)
    with cf.ThreadPoolExecutor(16) as pool:
        done = list(pool.map(lambda s: read(s, a.work, stop), found))
    if not all(done):
        print(f"{done.count(False)} of {len(found)} surveys still to read: run it again.")
        raise SystemExit(2)
    for s in found:
        if "bad" in s["bag"]:
            print("left out:", s["url"].rsplit("/", 1)[-1], "-", s["bag"]["bad"])
    good = [s for s in found if "bad" not in s["bag"] and len(water(s, a.work)[0]) >= 10]
    places = {f["attributes"]["locncode"]: f["attributes"]["loc_desc"] for f in json.loads(get(PLACES)[0])["features"]}
    places = {**MORE_PLACES, **places}
    lidar = [s for s in good if s["lidar"]]
    harbours = newest_only([s for s in good if not s["lidar"]], a.work)

    data = json.load(open(EXTRAS, encoding="utf-8"))
    before = {s["id"]: s.get("added", a.today) for s in data["surveys"] if s["id"].startswith("wa-")}
    new = [entry(s, a.work, places, a.today, before) for s in sorted(lidar + harbours, key=lambda s: s["url"])]
    data["surveys"] = [s for s in data["surveys"] if not s["id"].startswith("wa-")] + new
    data["built"], data["count"] = a.today, len(data["surveys"])
    if HOST not in data["sources"]:
        data["sources"].append(HOST)
    with open(EXTRAS, "w", encoding="utf-8", newline="\n") as f:
        f.write(json.dumps(data, ensure_ascii=False, separators=(",", ":")))
    print(f"{len(lidar)} LiDAR and {len(harbours)} harbour surveys listed ({len(found)} looked at), "
          f"{os.path.getsize(EXTRAS) // 1024} KB")


if __name__ == "__main__":
    main()
