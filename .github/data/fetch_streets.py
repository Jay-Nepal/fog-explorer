#!/usr/bin/env python3
"""Fetches Singapore's named, walkable streets from OpenStreetMap (Overpass API)
and writes a small gzipped JSON file that is packed into the app.

Usage: fetch_streets.py OUTPUT.json.gz
Keep QUERY in step with StreetImporter.kt (used there only as a fallback).
"""
import gzip
import json
import sys
import time
import urllib.parse
import urllib.request

ENDPOINTS = [
    "https://overpass-api.de/api/interpreter",
    "https://overpass.private.coffee/api/interpreter",
    "https://maps.mail.ru/osm/tools/overpass/api/interpreter",
]

QUERY = """
[out:json][timeout:600];
area["ISO3166-1"="SG"][admin_level=2]->.sg;
way(area.sg)["highway"]["name"]
  ["highway"!~"^(motorway|motorway_link|trunk_link|construction|proposed|raceway|bus_guideway|busway|elevator|steps|platform|corridor|bridleway|footway|path|cycleway|track|via_ferrata)$"]
  ["access"!~"^(private|no)$"]
  ["foot"!~"^no$"]
  ["area"!="yes"];
out tags geom;
"""


def fetch():
    body = urllib.parse.urlencode({"data": QUERY}).encode()
    errors = []
    for attempt in range(3):
        for url in ENDPOINTS:
            try:
                print(f"asking {url} (round {attempt + 1})", flush=True)
                req = urllib.request.Request(url, data=body, headers={
                    "User-Agent": "FogExplorer/0.1 (data build for a personal Android app)",
                })
                with urllib.request.urlopen(req, timeout=900) as resp:
                    data = json.load(resp)
                remark = data.get("remark", "")
                if "error" in remark.lower():
                    raise RuntimeError(remark)
                ways = [e for e in data.get("elements", []) if e.get("type") == "way"]
                if len(ways) < 5000:
                    raise RuntimeError(f"only {len(ways)} ways, looks incomplete")
                return ways
            except Exception as e:  # noqa: BLE001
                print(f"  failed: {e}", flush=True)
                errors.append(f"{url}: {e}")
        time.sleep(60)
    sys.exit("all servers failed:\n" + "\n".join(errors))


def main():
    ways = fetch()
    slim = []
    for w in ways:
        tags = w.get("tags", {})
        geometry = [{"lat": round(p["lat"], 6), "lon": round(p["lon"], 6)}
                    for p in w.get("geometry", []) if p]
        if len(geometry) < 2 or "name" not in tags:
            continue
        slim.append({
            "type": "way",
            "id": w["id"],
            "tags": {"name": tags["name"], "highway": tags.get("highway", "")},
            "geometry": geometry,
        })
    slim.sort(key=lambda w: w["id"])  # stable output, so unchanged data makes no commit
    out = {"generator": "fog-explorer fetch_streets.py", "elements": slim}
    raw = json.dumps(out, separators=(",", ":"), ensure_ascii=False).encode()
    with open(sys.argv[1], "wb") as f:
        f.write(gzip.compress(raw, compresslevel=9, mtime=0))
    print(f"wrote {len(slim)} streets, {len(raw) / 1e6:.1f} MB raw, "
          f"{len(gzip.compress(raw, 9, mtime=0)) / 1e6:.1f} MB gzipped")


if __name__ == "__main__":
    main()
