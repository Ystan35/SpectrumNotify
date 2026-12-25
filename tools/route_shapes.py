"""
Adds road-following lines to app/src/main/assets/bus.json: for every UM shuttle route, the road path between each pair of
consecutive stops, from the OSRM demo server (OpenStreetMap roads, driving, one-way streets respected).

    python tools/route_shapes.py app/src/main/assets/bus.json            # every UM route
    python tools/route_shapes.py app/src/main/assets/bus.json D          # only route D
    python tools/route_shapes.py --self-check                            # which path is picked; no network

Rapid KL and train routes are left alone (tools/gtfs_shapes.py has their official lines).
Each route gets "shape": one list per stop-to-stop segment of [lat, lng] points (empty when a stop has no
coordinates; the app then draws nothing for that segment). Run it again after adding stops or coordinates.
Map data (c) OpenStreetMap contributors, under the ODbL; routed by OSRM.
"""
import json
import sys
import time
import urllib.request
from math import cos, hypot, radians

OSRM = "https://router.project-osrm.org/route/v1/driving/{a};{b}?overview=full&geometries=geojson"
# footpaths ignore one-way streets: used when the driving path is a long detour (a stop snapped to the far side
# of a divided road, or a bus-only road the car profile does not know)
FOOT = "https://routing.openstreetmap.de/routed-foot/route/v1/driving/{a};{b}?overview=full&geometries=geojson"
DETOUR = 2.5
# a short straight distance can wrongly reject a car route that is about as long as the foot route
CAR_VS_FOOT = 1.15
# (route, from, to) left off the map: the ANGK position is not a bus stop, and the only path found is a walking route
SKIP_SEGMENTS = {("C", "ANGK", "PP")}
# points closer than this to the simplified line are dropped: not visible on the map, and phones download the file
SIMPLIFY_M = 3
CREDIT = "Road lines: (c) OpenStreetMap contributors (ODbL), routed by OSRM"


def metres(p, q):
    import math
    return 6371000 * math.hypot(math.radians(q[0] - p[0]), math.radians(q[1] - p[1]) * math.cos(math.radians(p[0])))


def length(pts):
    return sum(metres(p, q) for p, q in zip(pts, pts[1:]))


def xy(p):
    return (p[1] * 111320 * cos(radians(3.1)), p[0] * 110574)


def project(p, a, b):
    """(metres from p to segment ab, fraction along ab of the nearest point)."""
    (px, py), (ax, ay), (bx, by) = xy(p), xy(a), xy(b)
    dx, dy = bx - ax, by - ay
    t = 0.0 if dx == dy == 0 else max(0.0, min(1.0, ((px - ax) * dx + (py - ay) * dy) / (dx * dx + dy * dy)))
    return hypot(px - ax - t * dx, py - ay - t * dy), t


def simplify(pts):
    """Douglas-Peucker: always keeps the first and last point."""
    if len(pts) < 3:
        return pts
    far, k = max((project(pts[i], pts[0], pts[-1])[0], i) for i in range(1, len(pts) - 1))
    if far <= SIMPLIFY_M:
        return [pts[0], pts[-1]]
    return simplify(pts[:k + 1])[:-1] + simplify(pts[k:])


def save(d, p):
    """The one way both line scripts write bus.json: segments simplified, 5 decimals, no indentation, map credit."""
    for r in d["routes"]:
        if "shape" in r:
            r["shape"] = [simplify([[round(a, 5), round(b, 5)] for a, b in s]) for s in r["shape"]]
    if "OpenStreetMap" not in d.get("source", ""):
        d["source"] = "; ".join(x for x in (d.get("source", ""), CREDIT) if x)
    # built first, so a failure cannot leave the file half written
    text = json.dumps(d, ensure_ascii=False, separators=(",", ":")) + "\n"
    with open(p, "w", encoding="utf-8", newline="\n") as f:
        f.write(text)


def best_path(a, b):
    car = path(a, b)
    straight = metres(a, b)
    if car and length(car) <= DETOUR * straight:
        return car
    time.sleep(1.1)
    foot = path(a, b, FOOT)
    if foot and (not car or length(car) > CAR_VS_FOOT * length(foot)):
        return foot
    return car


def path(a, b, server=OSRM):
    url = server.format(a=f"{a[1]},{a[0]}", b=f"{b[1]},{b[0]}")
    req = urllib.request.Request(url, headers={"User-Agent": "SpectrumNotify-tools"})
    for attempt in range(4):
        try:
            with urllib.request.urlopen(req, timeout=30) as r:
                d = json.load(r)
            if d.get("code") == "Ok":
                return [[round(lat, 5), round(lng, 5)] for lng, lat in d["routes"][0]["geometry"]["coordinates"]]
            return []
        except Exception as e:
            print("  retry", attempt + 1, e, file=sys.stderr)
            time.sleep(2 * (attempt + 1))
    return []


def main(p, *only):
    d = json.load(open(p, encoding="utf-8"))
    pos = {pl["id"]: (pl["lat"], pl["lng"]) for pl in d["places"] if "lat" in pl and "lng" in pl}
    cache = {}
    for r in d["routes"]:
        if r.get("operator", "um") != "um" or (only and r["id"] not in only):
            continue
        segs = []
        for a, b in zip(r["stops"], r["stops"][1:]):
            if a not in pos or b not in pos or a == b or (r["id"], a, b) in SKIP_SEGMENTS:
                segs.append([])
                continue
            if (a, b) not in cache:
                cache[(a, b)] = best_path(pos[a], pos[b])
                time.sleep(1.1)  # the demo server allows about one request a second
            segs.append(cache[(a, b)])
        r["shape"] = segs
        print(r["id"], sum(1 for s in segs if s), "of", len(segs), "segments")
    save(d, p)


def self_check():
    """best_path() against made-up routes: a is 111 m from b, so anything over 278 m by car is a detour."""
    global path
    real, sleep = path, time.sleep
    a, b = (3.0, 101.0), (3.001, 101.0)
    line = lambda deg: [list(a), [3.0, 101.0 + deg], list(b)]   # the further out, the longer
    time.sleep = lambda s: None
    try:
        for car, foot, want in ((line(0.0050), line(0.0046), "car"),    # detour, within CAR_VS_FOOT of foot
                                (line(0.0050), line(0.0030), "foot"),   # detour, well over foot
                                (line(0.0009), line(0.0001), "car")):   # under the detour limit
            path = lambda a, b, server=OSRM: foot if server == FOOT else car
            assert best_path(a, b) == (car if want == "car" else foot), (want, length(car), length(foot))
    finally:
        path, time.sleep = real, sleep
    skip_check()
    print("self-check OK")


def skip_check():
    """main() leaves a SKIP_SEGMENTS segment empty and never asks for its path."""
    global best_path
    import os
    import tempfile
    real, sleep, asked = best_path, time.sleep, []
    time.sleep = lambda s: None
    best_path = lambda a, b: asked.append((a, b)) or [list(a), list(b)]
    try:
        with tempfile.TemporaryDirectory() as tmp:
            p = os.path.join(tmp, "bus.json")
            with open(p, "w", encoding="utf-8") as f:
                json.dump({"places": [{"id": i, "lat": n, "lng": 101} for n, i in enumerate(("CFS", "ANGK", "PP"))],
                           "routes": [{"id": "C", "stops": ["CFS", "ANGK", "PP"]}]}, f)
            main(p)
            with open(p, encoding="utf-8") as f:
                shape = json.load(f)["routes"][0]["shape"]
        assert shape[1] == [] and len(shape[0]) == 2 and asked == [((0, 101), (1, 101))], (shape, asked)
    finally:
        best_path, time.sleep = real, sleep


if __name__ == "__main__":
    if sys.argv[1:] == ["--self-check"]:
        self_check()
    else:
        main(*sys.argv[1:])
