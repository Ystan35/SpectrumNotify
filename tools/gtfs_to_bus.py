#!/usr/bin/env python3
"""
Adds Rapid KL bus routes from Prasarana's official GTFS feed to app/src/main/assets/bus.json.

    curl -L -o rapid.zip "https://api.data.gov.my/gtfs-static/prasarana?category=rapid-bus-kl"
    curl -L -o rail.zip "https://api.data.gov.my/gtfs-static/prasarana?category=rapid-rail-kl"
    python3 tools/gtfs_to_bus.py rapid.zip T789 750 751 770 772 780 PJ01 PJ02 T786 T790 --rail rail.zip

For each route and each direction: the stop order and minutes between stops (from the weekday trip with the most
stops in that direction), "towards" (where that direction goes), the service bands (start, end, minutes between
buses, from frequencies.txt) for weekdays and weekends, and every stop as a place with its coordinates. A loop
(T789) is one direction. Long routes keep only their stops within KEEP_KM of UM Central plus both ends, so the
planner (which tries every ride of the day on the phone) stays quick and a ride "towards Hab Pasar Seni" still
works. --rail adds the LRT / MRT stations within RAIL_KM of UM Central as places of kind "rail" (R6). Place ids are "R" + the stop code ("KL1109 PERPUSTAKAAN UM" -> R1109) unless a
stop is mapped onto an existing UM shuttle place in SAME_PLACE. Existing routes and places with the same ids are
replaced; everything else in bus.json is kept. Bump generatedAt so phones download the new file.
"""
import csv
import io
import json
import math
import os
import re
import sys
import zipfile
from collections import defaultdict
from datetime import date

BUS_JSON = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "assets", "bus.json")

# GTFS stop_id -> existing bus.json place id, where a Rapid stop is the same place as a UM shuttle stop
SAME_PLACE = {
    "1006747": "CFS",  # KL1108 PUSAT ASASI SAINS UM = Centre for Foundation in Science (PASUM)
}

UM_CENTRAL = (3.121085, 101.653628)
# a Rapid KL stop this close to a UM shuttle stop is the same stop: one place, the UM name, the Rapid name as an alias
SAME_STOP_M = 40
KEEP_KM = 5.0
RAIL_KM = 3.0

DAYS = {"monday": 1, "tuesday": 2, "wednesday": 3, "thursday": 4, "friday": 5, "saturday": 6, "sunday": 7}


def read(z, name):
    with z.open(name) as f:
        return list(csv.DictReader(io.TextIOWrapper(f, encoding="utf-8-sig")))


def minutes(t):
    h, m, s = (int(x) for x in t.split(":"))
    return h * 60 + m + s / 60


def hm(m):
    m = int(round(m))
    return "%02d:%02d" % (m // 60, m % 60)


def nice(name):
    """'KL1109 PERPUSTAKAAN UM' -> 'Perpustakaan UM (KL1109)'; '(M) ' marks are dropped."""
    name = re.sub(r"^\(M\)\s*", "", name.strip())
    m = re.match(r"^([A-Z]{2}\d{2,4})\s+(.*)$", name)
    code, rest = (m.group(1), m.group(2)) if m else ("", name)
    keep = {"UM", "LRT", "MRT", "PKNS", "KL", "SK", "SMK", "UIA", "PPUM", "KWSP", "USJ", "KTM", "PJ"}

    def word(w):
        # capitalise each part of "AR-RAHMAN", "KERINCHI/KL", "(TIMUR)"
        return re.sub(r"[A-Za-z]+", lambda m: m.group(0) if m.group(0) in keep else m.group(0).capitalize(), w)
    text = " ".join(word(w) for w in rest.split())
    return f"{text} ({code})" if code else text


def km(lat, lng):
    a, b = UM_CENTRAL
    return 6371 * math.hypot(math.radians(lat - a), math.radians(lng - b) * math.cos(math.radians(a)))


def towards(name):
    """'Hab Pasar Seni' from a headsign or a last stop name ('KL1234 HAB PASAR SENI' -> 'Hab Pasar Seni')."""
    n = nice(name)
    return re.sub(r"\s*\([A-Z]{2}\d{2,4}\)$", "", n)


def rail(zip_path, places):
    """LRT / MRT stations near UM as places: 'LRT Universiti', kind 'rail', the line's name."""
    z = zipfile.ZipFile(zip_path)
    lines = {r["route_id"]: r for r in read(z, "routes.txt")}
    added = []
    for s in read(z, "stops.txt"):
        lat, lng = float(s["stop_lat"]), float(s["stop_lon"])
        if km(lat, lng) > RAIL_KM or s.get("category") not in ("LRT", "MRT"):
            continue
        line = lines.get(s["route_id"]) or lines.get("KGL" if s["route_id"] == "MRT" else "")
        pid = "S" + s["stop_id"]
        name = s["category"] + " " + " ".join(w.capitalize() for w in s["stop_name"].split())
        places[pid] = {"id": pid, "name": name, "stop": False, "kind": "rail",
                       "line": (line["route_long_name"] if line else s["category"]).replace(" Line", " line"),
                       "lat": round(lat, 6), "lng": round(lng, 6)}
        added.append(name)
    print("stations: " + ", ".join(sorted(added)), file=sys.stderr)


def metres(a_lat, a_lng, b_lat, b_lng):
    return 6371000 * math.hypot(math.radians(a_lat - b_lat), math.radians(a_lng - b_lng) * math.cos(math.radians(a_lat)))


def same_stops(stops, places):
    """GTFS stop_id -> UM shuttle place id, for Rapid KL stops within SAME_STOP_M of a UM stop (UM Central is
    Rapid KL's 'Perpustakaan UM (KL1109)'), plus the ones set by hand in SAME_PLACE."""
    um = [p for p in places.values() if p.get("stop") and "lat" in p and p.get("kind", "um") == "um" and not p["id"].startswith("R")]
    out = dict(SAME_PLACE)
    for sid, s in stops.items():
        lat, lng = float(s["stop_lat"]), float(s["stop_lon"])
        if km(lat, lng) > 3:
            continue
        best = min(um, key=lambda p: metres(lat, lng, p["lat"], p["lng"]), default=None)
        if best and metres(lat, lng, best["lat"], best["lng"]) <= SAME_STOP_M:
            out[sid] = best["id"]
    return out


def place_id(stop_id, stop_name, same=None):
    same = same if same is not None else SAME_PLACE
    if stop_id in same:
        return same[stop_id]
    m = re.search(r"([A-Z]{2})(\d{2,4})", stop_name)
    return "R" + (m.group(2) if m else stop_id)


def main(zip_path, wanted, rail_zip=None):
    z = zipfile.ZipFile(zip_path)
    routes = {r["route_short_name"]: r for r in read(z, "routes.txt")}
    stops = {s["stop_id"]: s for s in read(z, "stops.txt")}
    trips = read(z, "trips.txt")
    service_days = {}
    for c in read(z, "calendar.txt"):
        service_days[c["service_id"]] = sorted(d for k, d in DAYS.items() if c.get(k) == "1")
    times = defaultdict(list)
    want_ids = {routes[w]["route_id"] for w in wanted if w in routes}
    trip_ids = {t["trip_id"] for t in trips if t["route_id"] in want_ids}
    for r in read(z, "stop_times.txt"):
        if r["trip_id"] in trip_ids:
            times[r["trip_id"]].append(r)
    freqs = defaultdict(list)
    for f in read(z, "frequencies.txt"):
        if f["trip_id"] in trip_ids:
            freqs[f["trip_id"]].append(f)

    data = json.load(open(BUS_JSON, encoding="utf-8"))
    places = {p["id"]: p for p in data["places"]}
    same = same_stops(stops, places)
    # the Rapid KL ids those stops had before they were merged, so a saved home stop or recent pick still finds them
    merged = dict(data.get("merged", {}))
    for sid, pid in same.items():
        old = place_id(sid, stops[sid]["stop_name"], {})
        if old != pid:
            merged[old] = pid
            places.pop(old, None)
    out_routes = [r for r in data["routes"] if r["id"] not in wanted]

    for short in wanted:
        if short not in routes:
            print(f"{short}: not in this GTFS feed (discontinued or renamed?) - skipped", file=sys.stderr)
            continue
        r = routes[short]
        rtrips = [t for t in trips if t["route_id"] == r["route_id"]]

        def nstops(t):
            return len(times[t["trip_id"]])
        weekday = [t for t in rtrips if 1 in service_days.get(t["service_id"], [])]
        dirs = sorted({t.get("direction_id", "0") or "0" for t in (weekday or rtrips)})
        for d in dirs:
            pool = [t for t in (weekday or rtrips) if (t.get("direction_id", "0") or "0") == d]
            pattern = max(pool, key=nstops)
            rows = sorted(times[pattern["trip_id"]], key=lambda x: int(x["stop_sequence"]))
            loop = rows[0]["stop_id"] == rows[-1]["stop_id"]
            # stops near campus, and both ends (a loop keeps everything)
            keep = [k for k, row in enumerate(rows) if loop or k in (0, len(rows) - 1) or
                    km(float(stops[row["stop_id"]]["stop_lat"]), float(stops[row["stop_id"]]["stop_lon"])) <= KEEP_KM]
            if not loop and len(keep) <= 2:
                continue
            t0 = minutes(rows[0]["departure_time"])
            ids, offs = [], []
            for k in keep:
                row = rows[k]
                s = stops[row["stop_id"]]
                pid = place_id(row["stop_id"], s["stop_name"], same)
                ids.append(pid)
                offs.append(round(minutes(row["arrival_time"]) - t0))
                if pid not in places or pid.startswith("R"):
                    old = places.get(pid, {})
                    places[pid] = {**old, "id": pid, "name": old.get("name") if pid in SAME_PLACE.values() else nice(s["stop_name"]),
                                   "stop": True, "kind": "rapid", "lat": round(float(s["stop_lat"]), 6), "lng": round(float(s["stop_lon"]), 6)}
                else:
                    # an existing UM shuttle place: keep its name, add the coordinates, and Rapid KL's name for it
                    places[pid].setdefault("lat", round(float(s["stop_lat"]), 6))
                    places[pid].setdefault("lng", round(float(s["stop_lon"]), 6))
                    rname = nice(s["stop_name"])
                    places[pid]["rapidName"] = rname
                    code = re.search(r"\(([A-Z]{2}\d{2,4})\)$", rname)
                    bare = re.sub(r"\s*\([A-Z]{2}\d{2,4}\)$", "", rname)
                    aka = places[pid].get("aka", [])
                    for a in [bare] + ([code.group(1)] if code else []):
                        if a.lower() != places[pid]["name"].lower() and a not in aka:
                            aka.append(a)
                    places[pid]["aka"] = aka
            bands = []
            for t in rtrips:
                if (t.get("direction_id", "0") or "0") != d:
                    continue
                for f in freqs[t["trip_id"]]:
                    bands.append({"days": service_days.get(t["service_id"], []), "from": hm(minutes(f["start_time"])),
                                  "to": hm(minutes(f["end_time"])), "every": int(f["headway_secs"]) // 60})
            # one band per (days, from): both directions' trips can repeat the same band
            seen, uniq = set(), []
            for b in sorted(bands, key=lambda b: (b["days"][0] if b["days"] else 9, b["from"])):
                k = (tuple(b["days"]), b["from"])
                if k not in seen:
                    seen.add(k); uniq.append(b)
            head = pattern.get("trip_headsign") or stops[rows[-1]["stop_id"]]["stop_name"]
            route = {
                "id": short, "operator": "rapid", "name": r["route_long_name"], "color": "#" + (r.get("route_color") or "008716"),
                "loop": loop, "stops": ids, "offsets": offs, "bands": uniq,
            }
            if not loop:
                route["towards"] = towards(head)
            out_routes.append(route)
            print(f"{short} {route.get('towards', 'loop')}: {len(ids)} of {len(rows)} stops, {offs[-1]} min end to end, {len(uniq)} bands", file=sys.stderr)

    if rail_zip:
        rail(rail_zip, places)
    data["merged"] = merged
    data["routes"] = out_routes
    data["places"] = list(places.values())
    data["generatedAt"] = date.today().isoformat()
    with open(BUS_JSON, "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, indent=1)
        f.write("\n")


if __name__ == "__main__":
    if len(sys.argv) < 3:
        sys.exit(__doc__)
    args = sys.argv[2:]
    rail_zip = None
    if "--rail" in args:
        k = args.index("--rail"); rail_zip = args[k + 1]; args = args[:k] + args[k + 2:]
    main(sys.argv[1], args, rail_zip)
