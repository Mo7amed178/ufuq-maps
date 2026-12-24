import sys, json, math, osmium
from collections import defaultdict

# Fuel stations for the app (app/src/main/assets/fuel_stations.json), from the map's OSM file:
#   python map/build-fuel.py map/data/sources/gcc_states.osm.pbf app/src/main/assets/fuel_stations.json
# Each station also gets the named main roads beside it (within ROAD_M; often the main road and its
# service road), so the car can list the stations on your own road far ahead. "rd" = list of
# [names "a|b", ref "65;40", direction of travel there (degrees), 1 one-way / 0 both ways].

ROAD_M = 150
MAIN = {"motorway", "trunk", "primary", "secondary", "tertiary"}
CELL = 0.005          # about 500 m

out = []
class Stations(osmium.SimpleHandler):
    def add(self, kind, oid, lon, lat, t):
        g = lambda k: t.get(k) or ""
        out.append({"id": f"{kind}{oid}", "lon": round(lon, 6), "lat": round(lat, 6),
                    "name": g("name"), "ar": g("name:ar"), "en": g("name:en"), "brand": g("brand")})
    def node(self, n):
        if n.tags.get("amenity") == "fuel" and n.location.valid():
            self.add("n", n.id, n.location.lon, n.location.lat, n.tags)
    def way(self, w):
        if w.tags.get("amenity") != "fuel": return
        pts = [(nd.lon, nd.lat) for nd in w.nodes if nd.location.valid()]
        if len(pts) < 3: return
        if pts[0] == pts[-1]: pts = pts[:-1]
        # centre of the station area
        self.add("w", w.id, sum(p[0] for p in pts) / len(pts), sum(p[1] for p in pts) / len(pts), w.tags)

def oneway(t):
    v = t.get("oneway")
    if v in ("yes", "true", "1"): return 1
    if v in ("-1", "reverse"): return -1
    if v == "no": return 0
    return 1 if t.get("highway") == "motorway" or t.get("junction") == "roundabout" else 0

roads = []                       # (tags, oneway)
grid = defaultdict(list)         # cell -> (road index, a, b)
class Roads(osmium.SimpleHandler):
    def way(self, w):
        if w.tags.get("highway") not in MAIN: return
        pts = [(n.lon, n.lat) for n in w.nodes if n.location.valid()]
        if len(pts) < 2: return
        t = {k: w.tags.get(k) or "" for k in ("name", "name:ar", "name:en", "ref", "highway", "oneway", "junction")}
        i = len(roads); roads.append((t, oneway(t)))
        for a, b in zip(pts, pts[1:]):
            for cx in range(int(min(a[0], b[0]) / CELL), int(max(a[0], b[0]) / CELL) + 1):
                for cy in range(int(min(a[1], b[1]) / CELL), int(max(a[1], b[1]) / CELL) + 1):
                    grid[(cx, cy)].append((i, a, b))

def dist(p, a, b):
    k = math.cos(math.radians(p[1])) * 111320; m = 110540
    ax, ay = (a[0] - p[0]) * k, (a[1] - p[1]) * m; bx, by = (b[0] - p[0]) * k, (b[1] - p[1]) * m
    dx, dy = bx - ax, by - ay; L = dx * dx + dy * dy
    t = 0 if L == 0 else max(0, min(1, -(ax * dx + ay * dy) / L))
    return math.hypot(ax + t * dx, ay + t * dy)

def bearing(a, b):
    k = math.cos(math.radians((a[1] + b[1]) / 2))
    return (math.degrees(math.atan2((b[0] - a[0]) * k, b[1] - a[1])) + 360) % 360

Stations().apply_file(sys.argv[1], locations=True)
Roads().apply_file(sys.argv[1], locations=True)

with_road = 0
for s in out:
    p = (s["lon"], s["lat"]); cx, cy = int(p[0] / CELL), int(p[1] / CELL)
    near = {}                                  # road -> (distance, segment)
    for i in range(cx - 1, cx + 2):
        for j in range(cy - 1, cy + 2):
            for (ri, a, b) in grid.get((i, j), []):
                d = dist(p, a, b)
                if d < ROAD_M and d < near.get(ri, (ROAD_M,))[0]: near[ri] = (d, a, b)
    rd = []
    for ri, (d, a, b) in sorted(near.items(), key=lambda e: e[1][0]):
        t, ow = roads[ri]
        names = "|".join(dict.fromkeys(n for n in (t["name"], t["name:ar"], t["name:en"]) if n))
        if not (names or t["ref"]): continue   # can't tell it's your road
        rb = bearing(a, b)
        if ow == -1: rb = (rb + 180) % 360
        e = [names, t["ref"], round(rb), 1 if ow else 0]
        if not any(x[0] == e[0] and x[1] == e[1] and x[2] == e[2] for x in rd): rd.append(e)
    if rd: s["rd"] = rd[:4]; with_road += 1

named = sum(1 for s in out if s["name"] or s["ar"] or s["en"])
print(len(out), "stations,", named, "with a name,", with_road, "beside a named main road", file=sys.stderr)
json.dump(out, open(sys.argv[2], "w"), ensure_ascii=False, separators=(",", ":"))
