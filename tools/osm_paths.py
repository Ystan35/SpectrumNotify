#!/usr/bin/env python3
"""
Builds app/src/main/assets/walk.json, the walking network for "Walk me there", from OpenStreetMap data.

Input: OSM XML files (e.g. tiles from https://api.openstreetmap.org/api/0.6/map?bbox=...) or one Overpass/extract
XML. Keeps the ways people can walk on (footpaths, steps, service roads, streets; not motorways, trunks or private
ways), joins them where they share a node, and writes junctions and the paths between them:

  {"v": 1, "attrib": "...", "bbox": [s, w, n, e],
   "nodes": [lat0, lng0, lat1, lng1, ...]          # junctions, in 1e-6 degrees
   "names": ["", "Jalan Universiti", ...],
   "edges": [[a, b, kind, name, [dlat, dlng, ...]], ...]}  # the points between a and b, as offsets from a, 1e-6 deg

kind: 0 footpath, 1 steps, 2 small road (service, residential), 3 main road, 4 crossing.
The data is (c) OpenStreetMap contributors, under the ODbL; the app shows that on the walk screen.

  python3 -I tools/osm_paths.py OUT.json tile1.osm tile2.osm ...
"""
import json
import sys
import xml.etree.ElementTree as ET

FOOT = {"footway", "path", "pedestrian", "corridor", "cycleway", "track", "bridleway"}
SMALL = {"service", "residential", "living_street", "unclassified", "road"}
MAIN = {"tertiary", "tertiary_link", "secondary", "secondary_link", "primary", "primary_link"}
NO = {"no", "private"}
YES = {"yes", "designated", "permissive", "official"}


def kind_of(t):
    hw = t.get("highway")
    if t.get("area") == "yes" and hw != "pedestrian":
        return None
    foot = t.get("foot", "")
    if hw in ("motorway", "motorway_link", "trunk", "trunk_link", "construction", "proposed", "platform", "raceway", "bus_guideway"):
        return None if foot not in YES else 2
    if foot in NO:
        return None
    if t.get("access", "") in NO and foot not in YES:
        return None
    if hw == "steps":
        return 1
    if hw == "footway" and t.get("footway") == "crossing":
        return 4
    if hw in FOOT:
        return 0
    if hw in SMALL:
        return 2
    if hw in MAIN:
        return 3
    return None


def main(out, files):
    coords = {}
    ways = {}
    for f in files:
        root = ET.parse(f).getroot()
        for n in root.iter("node"):
            coords[n.get("id")] = (round(float(n.get("lat")) * 1e6), round(float(n.get("lon")) * 1e6))
        for w in root.iter("way"):
            t = {c.get("k"): c.get("v") for c in w.iter("tag")}
            k = kind_of(t)
            if k is None:
                continue
            refs = [nd.get("ref") for nd in w.iter("nd")]
            if len(refs) >= 2:
                name = t.get("name") or t.get("name:en") or t.get("name:ms") or ""
                ways[w.get("id")] = (k, name, refs)   # tiles overlap: the same way is kept once
    # junctions: where ways meet, and their ends
    use = {}
    for k, name, refs in ways.values():
        for i, r in enumerate(refs):
            if r not in coords:
                continue
            use[r] = use.get(r, 0) + (2 if i in (0, len(refs) - 1) else 1)
    junction = {r for r, c in use.items() if c >= 2}
    index, nodes = {}, []

    def node(r):
        if r not in index:
            index[r] = len(index)
            nodes.extend(coords[r])
        return index[r]

    names, name_ix = [""], {"": 0}
    edges, seen = [], set()
    for k, name, refs in ways.values():
        refs = [r for r in refs if r in coords]
        if len(refs) < 2:
            continue
        if name not in name_ix:
            name_ix[name] = len(names)
            names.append(name)
        start = 0
        for i in range(1, len(refs)):
            if refs[i] in junction or i == len(refs) - 1:
                a, b = refs[start], refs[i]
                mid = refs[start + 1:i]
                key = (min(a, b), max(a, b), tuple(mid) if a < b else tuple(reversed(mid)))
                if a != b and key not in seen:
                    seen.add(key)
                    ia, ib = node(a), node(b)
                    la, lo = coords[a]
                    geom = []
                    for m in mid:
                        geom += [coords[m][0] - la, coords[m][1] - lo]
                    edges.append([ia, ib, k, name_ix[name], geom])
                start = i
    lats = nodes[0::2]; lngs = nodes[1::2]
    doc = {"v": 1, "attrib": "Map data (c) OpenStreetMap contributors, ODbL",
           "bbox": [min(lats) / 1e6, min(lngs) / 1e6, max(lats) / 1e6, max(lngs) / 1e6],
           "nodes": nodes, "names": names, "edges": edges}
    with open(out, "w") as fh:
        json.dump(doc, fh, separators=(",", ":"))
    print(f"{len(ways)} ways, {len(nodes) // 2} junctions, {len(edges)} paths, {len(names)} names -> {out}")


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2:])
