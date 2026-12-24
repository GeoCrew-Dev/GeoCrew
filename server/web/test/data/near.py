# Which of some shapes lie within a distance of others, by shapely in an equidistant plane laid by PROJ at the middle:
# python3 near.py > near.json
import json, math, random
from pyproj import Transformer
from shapely.geometry import shape
from shapely.ops import transform
random.seed(11)
LON, LAT = 108.7, 34.1
flat = Transformer.from_crs('EPSG:4490', f'+proj=aeqd +lat_0={LAT} +lon_0={LON} +ellps=GRS80', always_xy=True).transform
def at(r=0.03): return [round(LON + random.uniform(-r, r), 7), round(LAT + random.uniform(-r, r), 7)]
def ring(c, r, n=6): return [[round(c[0] + r * math.cos(2 * math.pi * i / n), 7), round(c[1] + r * math.sin(2 * math.pi * i / n), 7)] for i in range(n)] + [[round(c[0] + r, 7), c[1]]]
def make(i):
    c = at(); k = i % 6
    if k in (0, 1): return {'type': 'Point', 'coordinates': c}
    if k == 2: return {'type': 'LineString', 'coordinates': [c] + [at(0.04) if j == 1 else [round(c[0] + 0.004 * j, 7), round(c[1] + random.uniform(-.004, .004), 7)] for j in range(1, 4)]}
    if k == 3: return {'type': 'Polygon', 'coordinates': [ring(c, 0.006), ring(c, 0.003)[::-1]]}
    if k == 4: return {'type': 'MultiPolygon', 'coordinates': [[ring(c, 0.002)], [ring(at(), 0.003)]]}
    return {'type': 'MultiPoint', 'coordinates': [c, at()]}
shapes = [make(i) for i in range(72)]
flatly = [transform(flat, shape(g)) for g in shapes]
cases = []
for d in (30, 150, 500, 1000):
    a, b = range(0, 12), range(12, 72)
    far = {j: min(flatly[i].distance(flatly[j]) for i in a) for j in b}
    # Too close to call within a thousandth: left out.
    cases.append({'metres': d, 'near': [j for j in b if far[j] <= d], 'unsure': [j for j in b if abs(far[j] - d) < d / 1000 + 0.05]})
print(json.dumps({'about': 'By shapely and PROJ: test/data/near.py. The first 12 shapes are looked from.', 'shapes': shapes, 'cases': cases}))
