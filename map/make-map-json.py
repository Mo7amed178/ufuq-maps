import sys, json, gzip, hashlib, shutil, struct, pathlib

# Puts a map and its fuel stations in a folder, ready to go online, with the map.json the app asks for:
#   python map/make-map-json.py map/gcc-states.pmtiles app/src/main/assets/fuel_stations.json out/
# The fuel stations must be made (map/build-fuel.py) from the same OSM file as the map.
src, fuel, out = map(pathlib.Path, sys.argv[1:4])
out.mkdir(parents=True, exist_ok=True)

with open(src, "rb") as f:
    head = f.read(127)
    offset, length = struct.unpack_from("<QQ", head, 24)
    f.seek(offset); meta = f.read(length)
if head[97] == 2: meta = gzip.decompress(meta)
date = json.loads(meta)["planetiler:osm:osmosisreplicationtime"].replace("\\:", ":")
stamp = date[:16].replace(":", "").replace("-", "")

def put(path, name):
    shutil.copyfile(path, out / name)
    h = hashlib.sha256()
    with open(path, "rb") as f:
        while b := f.read(1 << 20): h.update(b)
    return name, path.stat().st_size, h.hexdigest()

m, msize, msha = put(src, f"gcc-{stamp}.pmtiles")
u, usize, usha = put(fuel, f"fuel-{stamp}.json")
(out / "map.json").write_text(json.dumps({"date": date, "file": m, "size": msize, "sha256": msha,
                                          "fuel": u, "fuelSize": usize, "fuelSha256": usha}, indent=1) + "\n")
print((out / "map.json").read_text())
