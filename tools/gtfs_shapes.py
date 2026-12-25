#!/usr/bin/env python3
"""
Adds the official lines to the Rapid KL bus and train routes in app/src/main/assets/bus.json: GTFS shapes.txt cut
between consecutive stops, as route["shape"] (the same form tools/route_shapes.py writes for the UM shuttle).

    python tools/gtfs_shapes.py app/src/main/assets/bus.json rapid.zip feeder.zip rail.zip

The zips are the ones tools/gtfs_to_bus.py reads, from https://api.data.gov.my/gtfs-static/prasarana
(?category=rapid-bus-kl, rapid-bus-mrtfeeder, rapid-rail-kl); the lines in the app are from the feeds of 2026-12-23.
Road fallbacks: map data (c) OpenStreetMap contributors, under the ODbL; routed by OSRM. Run it again after gtfs_to_bus.py (which drops "shape").
A bus segment whose shape passes more than OFF_M from a stop, or jumps more than JUMP_M between two points, is
taken from the road network instead (route_shapes.py). UM shuttle routes are not touched.
"""
import csv
import io
import json
import sys
import time
import zipfile
from collections import defaultdict
from math import hypot

from route_shapes import best_path, project, save, xy

OFF_M = 80
# a station's point is the middle of the station, further from its track
RAIL_OFF_M = 200
JUMP_M = 400


def place_stops(stops, line):
    """Where each stop sits on the line, in order along it: [(segment, fraction, metres off)], least total offset."""
    n = len(line) - 1
    cost, back = None, []
    proj = []
    for s in stops:
        row = [project(s, line[j], line[j + 1]) for j in range(n)]
        proj.append(row)
        # capped, so a stop the shape never reaches does not drag its neighbours along
        capped = [min(d, 2 * RAIL_OFF_M) for d, _ in row]
        if cost is None:
            cost = capped
            continue
        best, arg, new, frm = float("inf"), 0, [], []
        for j in range(n):
            if cost[j] < best:
                best, arg = cost[j], j
            new.append(best + capped[j])
            frm.append(arg)
        cost = new
        back.append(frm)
    j = min(range(n), key=cost.__getitem__)
    at = [j]
    for frm in reversed(back):
        j = frm[j]
        at.append(j)
    at.reverse()
    return [(j, proj[i][j][1], proj[i][j][0]) for i, j in enumerate(at)]


def point(line, j, t):
    (a, b) = line[j], line[j + 1]
    return [a[0] + t * (b[0] - a[0]), a[1] + t * (b[1] - a[1])]


def cut(stops, line, off_m=OFF_M):
    """One path per pair of consecutive stops, None where the line cannot be trusted."""
    at = place_stops(stops, line)
    out = []
    for (j, t, off), (k, u, off2) in zip(at, at[1:]):
        pts = [point(line, j, t)] + [list(p) for p in line[j + 1:k + 1]] + [point(line, k, max(u, t) if j == k else u)]
        jumps = any(hypot(xy(q)[0] - xy(p)[0], xy(q)[1] - xy(p)[1]) > JUMP_M for p, q in zip(line[j:k + 1], line[j + 1:k + 2]))
        out.append((None if max(off, off2) > off_m else [[round(a, 5), round(b, 5)] for a, b in pts], jumps))
    return out


def load(zips):
    """(shape id -> points, route short name -> the shape ids its trips use)."""
    shapes, of = {}, defaultdict(set)
    for p in zips:
        z = zipfile.ZipFile(p)
        pts = defaultdict(list)
        with z.open("shapes.txt") as f:
            for r in csv.DictReader(io.TextIOWrapper(f, encoding="utf-8-sig")):
                pts[r["shape_id"]].append((int(r["shape_pt_sequence"]), float(r["shape_pt_lat"]), float(r["shape_pt_lon"])))
        rows = lambda name: csv.DictReader(io.TextIOWrapper(z.open(name), encoding="utf-8-sig"))
        short = {r["route_id"]: r["route_short_name"] for r in rows("routes.txt")}
        for t in rows("trips.txt"):
            of[short.get(t["route_id"])].add(t.get("shape_id"))
        for k, v in pts.items():
            shapes[k] = [(a, b) for _, a, b in sorted(v)]
    return shapes, of


def main(path, *zips):
    d = json.load(open(path, encoding="utf-8"))
    pos = {p["id"]: (p["lat"], p["lng"]) for p in d["places"] if "lat" in p and "lng" in p}
    shapes, of = load(zips)
    for r in d["routes"]:
        if r.get("operator", "um") == "um":
            continue
        have = [i for i, s in enumerate(r["stops"]) if s in pos]
        for s in r["stops"]:
            if s not in pos:
                print(r["id"], "stop without coordinates, its segments are left empty:", s, file=sys.stderr)
        stops = [pos.get(s) for s in r["stops"]]
        placed = [stops[i] for i in have]
        # a train line has no shape ids in bus.json: its own line's shapes in the rail feed, never another line's
        ids = [s for s in r.get("shapes", []) if s in shapes]
        if not ids and r.get("operator") != "rapid":
            ids = sorted(s for s in of.get(r["id"], ()) if s in shapes)
        best = min(ids, key=lambda k: sum(off for _, _, off in place_stops(placed, shapes[k])), default=None) if len(placed) > 1 else None
        cuts = [(None, False)] * (len(stops) - 1)
        if best:
            for i, j, c in zip(have, have[1:], cut(placed, shapes[best], OFF_M if r.get("operator") == "rapid" else RAIL_OFF_M)):
                if j == i + 1:
                    cuts[i] = c
        elif r.get("operator") != "rapid":
            print(r["id"], "no shape of its own in the zips: left without a line", file=sys.stderr)
        segs, road = [], 0
        for i, (pts, jumps) in enumerate(cuts):
            # trains run long straight stretches; a bus shape that jumps is missing its corners
            if r.get("operator") == "rapid" and (pts is None or jumps) and stops[i] and stops[i + 1]:
                pts = best_path(stops[i], stops[i + 1]) if stops[i] != stops[i + 1] else []
                road += 1
                time.sleep(1.1)
            segs.append(pts or [])
        r["shape"] = segs
        print(r["id"], best, sum(1 for s in segs if len(s) >= 2), "of", len(segs), "segments,", road, "from the road network",
              "" if r.get("operator") == "rapid" else f"(jumps {sum(j for _, j in cuts)})")
    save(d, path)


if __name__ == "__main__":
    main(*sys.argv[1:])
