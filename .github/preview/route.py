#!/usr/bin/env python3
"""Plans a fake walk along real streets from the app's own street database.

Starts on the longest piece of Orchard Road and keeps turning onto connected
streets until the walk has TARGET points (10 m apart). Writes "lon lat" lines.
"""
import math
import sqlite3
import sys

TARGET = 160
db = sqlite3.connect(sys.argv[1])


def points(way):
    return db.execute(
        "SELECT lat, lon FROM street_point WHERE way_id=? ORDER BY seq", (way,)
    ).fetchall()


def dist(a, b):
    return math.hypot((a[0] - b[0]) * 111320, (a[1] - b[1]) * 111320 * math.cos(math.radians(1.3)))


start = db.execute(
    "SELECT w.id FROM way w JOIN street_point p ON p.way_id = w.id "
    "WHERE w.name = 'Orchard Road' GROUP BY w.id ORDER BY COUNT(*) DESC LIMIT 1"
).fetchone() or db.execute(
    "SELECT way_id FROM street_point WHERE lat BETWEEN 1.28 AND 1.31 AND lon BETWEEN 103.83 AND 103.86 "
    "GROUP BY way_id ORDER BY COUNT(*) DESC LIMIT 1"
).fetchone()

route = points(start[0])
used = {start[0]}
current = start[0]
for _ in range(60):
    if len(route) >= TARGET:
        break
    end = route[-1]
    nearby = db.execute(
        "SELECT way_id, seq, lat, lon FROM street_point WHERE lat BETWEEN ? AND ? AND lon BETWEEN ? AND ?",
        (end[0] - 0.00015, end[0] + 0.00015, end[1] - 0.00015, end[1] + 0.00015),
    ).fetchall()
    best = None
    for way, seq, lat, lon in nearby:
        if way == current or dist(end, (lat, lon)) > 15:
            continue
        pts = points(way)
        forward, backward = pts[seq:], pts[: seq + 1][::-1]
        leg = forward if len(forward) >= len(backward) else backward
        # Prefer streets not walked yet, then longer ones.
        score = (way not in used, len(leg))
        if len(leg) >= 2 and (best is None or score > best[0]):
            best = (score, way, leg)
    if best is None:
        break
    _, current, leg = best
    used.add(current)
    route += leg[1:]

route = route[:TARGET]
with open(sys.argv[2], "w") as f:
    f.write("\n".join(f"{lon:.6f} {lat:.6f}" for lat, lon in route) + "\n")
names = [r[0] for r in db.execute(
    f"SELECT DISTINCT name FROM way WHERE id IN ({','.join(map(str, used))})")]
print(f"route: {len(route)} points over {len(used)} street pieces: {', '.join(names)}")
