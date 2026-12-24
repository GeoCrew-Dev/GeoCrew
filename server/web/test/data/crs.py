# The places crs.test.js checks the web map against, worked out by GDAL and PROJ the way the phone does it (Crs.kt in
# android/storage): straight to EPSG:4490, or by way of WGS 84 where the phone goes so. Run with GDAL's Python; its
# version is written into the file:  python crs.py > crs.json
import json
from osgeo import gdal, osr

osr.UseExceptions()


def crs(text):
    s = osr.SpatialReference()
    s.SetFromUserInput(text)
    s.SetAxisMappingStrategy(osr.OAMS_TRADITIONAL_GIS_ORDER)
    return s


def move(a, b, xy):
    return list(osr.CoordinateTransformation(crs(a), crs(b)).TransformPoint(*xy)[:2])


def places(lon, lat, wide):
    """In the middle of a zone, near its edges, and a little past them, south and north."""
    return [[lon, lat], [lon - wide, 22.5], [lon + wide, 31.25], [lon + 0.4, 45.0], [lon - wide - 0.5, 39.9], [lon + wide / 3, 18.3]]


cases = []


def add(name, text, points, by_wgs84=False):
    out = []
    for p in points:
        xy = move('EPSG:4490' if not by_wgs84 else 'EPSG:4326', text, p)
        out.append([xy, move(text, 'EPSG:4326' if by_wgs84 else 'EPSG:4490', xy)])
    cases.append({'name': name, 'crs': text, 'points': out})


def series(first, count, start, step, wide):
    for i in range(count):
        c = first + i
        points = places(start + i * step, 36.0, wide)
        # The whole of the zone for the ends and some in between; the middle and one edge for the rest.
        add(crs(f'EPSG:{c}').GetName(), f'EPSG:{c}', points if i in (0, count // 2, count - 1) else points[:2])


for first6, cm6, runs3 in [
    (4491, 4502, [(4513, 21, 75), (4534, 21, 75)]),
    (2327, 2338, [(2349, 21, 75), (2370, 21, 75)]),
    (21413, 21453, [(2401, 21, 75), (2422, 21, 75)]),
    (4568, 4579, [(4652, 5, 75), (4766, 16, 90), (4782, 19, 75), (4812, 1, 132), (4822, 1, 135)]),
]:
    series(first6, 11, 75, 6, 3)
    series(cm6, 11, 75, 6, 3)
    for first, count, start in runs3:
        series(first, count, start, 3, 1.5)
for c in (32643, 32650, 32653, 32750):
    lon = (c % 100) * 6 - 183
    pts = places(lon, 36.0, 3)
    add(crs(f'EPSG:{c}').GetName(), f'EPSG:{c}', [[x, -y] for x, y in pts] if c > 32700 else pts)
add('Web Mercator', 'EPSG:3857', [[116.4, 39.9], [-70, -33], [0, 0]])
add('World Mercator', 'EPSG:3395', [[116.4, 39.9], [-70, -33]])
for c in (4490, 4326, 4610, 4214, 4555):
    add(crs(f'EPSG:{c}').GetName(), f'EPSG:{c}', [[116.4, 39.9], [87.6, 43.8]])
add('Hong Kong 1980 Grid', 'EPSG:2326', [[114.16, 22.28], [113.9, 22.4]], True)
for c, lon in ((3825, 119), (3826, 121)):
    add(crs(f'EPSG:{c}').GetName(), f'EPSG:{c}', [[lon, 24.0], [lon + 0.8, 25.1]], True)

wkt2 = lambda text: crs(text).ExportToWkt(['FORMAT=WKT2_2019'])
wkt1 = lambda text: crs(text).ExportToWkt(['FORMAT=WKT1_GDAL'])
esri = lambda text: crs(text).ExportToWkt(['FORMAT=WKT1_ESRI'])
here = [[114.5, 36.0], [115.6, 30.0], [113.0, 41.0]]
for name, f in (('WKT2', wkt2), ('WKT1', wkt1), ('ESRI', esri)):
    add(f'{name} of EPSG:4547', f('EPSG:4547'), here)
    add(f'{name} of EPSG:2383', f('EPSG:2383'), here)
    add(f'{name} of EPSG:32650', f('EPSG:32650'), [[117, 36], [119.9, 25]])


def named(datum, conversion):
    """A projection of someone's own, as GDAL writes one with no EPSG code (from a .prj): WKT2."""
    s = crs(conversion)
    s.SetProjCS('自定义')
    s.CopyGeogCSFrom(crs(datum))
    return s.ExportToWkt(['FORMAT=WKT2_2019'])


add('own meridian, WKT2', named('EPSG:4490', '+proj=tmerc +lat_0=0 +lon_0=114.5 +k=1 +x_0=500000 +y_0=0 +ellps=GRS80'), here)
add('own meridian on Xian 1980, WKT2', named('EPSG:4610', '+proj=tmerc +lat_0=0 +lon_0=114.5 +k=1 +x_0=500000 +y_0=0 +a=6378140 +rf=298.257'), here)
add('Albers for China, WKT2', named('EPSG:4490', '+proj=aea +lat_1=25 +lat_2=47 +lat_0=0 +lon_0=105 +x_0=0 +y_0=0 +ellps=GRS80'), here + [[80, 45], [130, 47]])
add('Lambert for China, WKT2', named('EPSG:4490', '+proj=lcc +lat_1=30 +lat_2=62 +lat_0=0 +lon_0=105 +x_0=0 +y_0=0 +ellps=GRS80'), here + [[80, 45], [130, 47]])
# With seven parameters of its own to WGS 84, as SevenParameters.wkt writes it.
shifts = '+proj=tmerc +lat_0=0 +lon_0=114 +k=1 +x_0=500000 +y_0=0 +ellps=krass +towgs84=15.8,-154.4,-82.3,0.5,-0.3,1.2,-0.8 +units=m'
add('own shifts, WKT2', wkt2(shifts), here, True)
add('own shifts, WKT1', wkt1(shifts), here, True)
# The same from the phone, word for word (SevenParameters.kt).
geog = 'GEOGCS["%s",DATUM["%s",SPHEROID["%s"],TOWGS84[-12.5,108,0.00001,0.35,-1.2,2,-4.5]],PRIMEM["Greenwich",0],UNIT["degree",0.0174532925199433]]'
xian = geog % ('7-parameter Xian 1980 (dx=-12.5, dy=108, dz=0.00001)', '7-parameter_Xian_1980', 'IAG 1975",6378140,298.257', )
add('seven parameters on the phone, degrees', xian.replace('298.257"]', '298.257]'), here, True)
beijing = (geog % ('7-parameter Beijing 1954', '7-parameter_Beijing_1954', 'Krassowsky 1940",6378245,298.3')).replace('298.3"]', '298.3]')
add('seven parameters on the phone, metres', 'PROJCS["7-parameter Beijing 1954 / Gauss-Kruger CM 117E (dx=-12.5, dy=108, dz=0.00001, x0=39500000)",' + beijing +
    ',PROJECTION["Transverse_Mercator"],PARAMETER["latitude_of_origin",0],PARAMETER["central_meridian",117],PARAMETER["scale_factor",1],'
    'PARAMETER["false_easting",39500000],PARAMETER["false_northing",0],UNIT["metre",1],AXIS["Easting",EAST],AXIS["Northing",NORTH]]', here, True)

proj = f'{osr.GetPROJVersionMajor()}.{osr.GetPROJVersionMinor()}.{osr.GetPROJVersionMicro()}'
text = json.dumps({'gdal': gdal.VersionInfo('RELEASE_NAME'), 'proj': proj, 'cases': cases}, ensure_ascii=False, separators=(',', ':'))
print(text.replace('{"name"', '\n{"name"'))
