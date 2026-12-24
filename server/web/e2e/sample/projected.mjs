// Layers in projected coordinate systems, as imported ones often are: the coordinates below were worked out by PROJ from
// the longitudes and latitudes beside them, so that a walk can tell whether the map puts them in the right place.
import { addLayer } from './layers.mjs'

const OWN_MERIDIAN =
  'PROJCRS["矿区 115.5",BASEGEOGCRS["China Geodetic Coordinate System 2000",DATUM["China 2000",ELLIPSOID["CGCS2000",6378137,298.257222101,LENGTHUNIT["metre",1]]],PRIMEM["Greenwich",0,ANGLEUNIT["degree",0.0174532925199433]],ID["EPSG",4490]],CONVERSION["unknown",METHOD["Transverse Mercator",ID["EPSG",9807]],PARAMETER["Latitude of natural origin",0,ANGLEUNIT["degree",0.0174532925199433],ID["EPSG",8801]],PARAMETER["Longitude of natural origin",115.5,ANGLEUNIT["degree",0.0174532925199433],ID["EPSG",8802]],PARAMETER["Scale factor at natural origin",1,SCALEUNIT["unity",1],ID["EPSG",8805]],PARAMETER["False easting",500000,LENGTHUNIT["metre",1],ID["EPSG",8806]],PARAMETER["False northing",0,LENGTHUNIT["metre",1],ID["EPSG",8807]]],CS[Cartesian,2],AXIS["(E)",east,ORDER[1],LENGTHUNIT["metre",1,ID["EPSG",9001]]],AXIS["(N)",north,ORDER[2],LENGTHUNIT["metre",1,ID["EPSG",9001]]]]'

const SAMPLES = [
  [[660508.023, 4432999.142], [115.88, 40.016]], [[662253.557, 4431258.647], [115.9, 40.0]], [[663990.311, 4429962.714], [115.92, 39.988]],
  [[662690.064, 4430823.583], [115.905, 39.996]], [[661634.508, 4432245.331], [115.893, 40.009]], [[663501.172, 4432840.71], [115.915, 40.014]],
]

// From 115.895° E 39.99° N by 115.905, 39.995 to 115.918, 39.99.
const LINE = [[39405624.949, 4429005.64], [39406485.86, 4429550.291], [39407589.358, 4428981.543]]

export async function projected(s) {
  const { leader, zhang } = s.people
  // CGCS2000, 3° zones, central meridian 114° E.
  const samples = await addLayer(s, 'samples', {
    name: '采样点', geometry_type: 'Point', crs: 'EPSG:4547', order: 4,
    fields: [{ id: 'no', name: '样品号', type: 'string' }, { id: 'depth', name: '取样深度', type: 'real' }],
    style: { kind: 'single', color: '#8e24aa', size: 7, shape: 'square', label: '样品号' },
  })
  // Xian 1980, zone 39: eastings with the zone in front.
  const lines = await addLayer(s, 'lines', {
    name: '勘探线', geometry_type: 'LineString', crs: 'EPSG:2363', order: 3.5,
    fields: [{ id: 'no', name: '线号', type: 'string' }], style: { kind: 'single', color: '#00897b', width: 4, label: '线号' },
  })
  // A mine's own central meridian, which only a WKT can say.
  const claim = await addLayer(s, 'claim', {
    name: '矿权范围', geometry_type: 'Polygon', crs: OWN_MERIDIAN, order: 0,
    fields: [{ id: 'name', name: '名称', type: 'string' }], style: { kind: 'single', color: '#d81b60', width: 2, fill: 0.05 },
  })
  // One the web map does not know: it says so.
  await addLayer(s, 'british', { name: '旧图数字化', geometry_type: 'Point', crs: 'EPSG:27700', order: 8, fields: [{ id: 'no', name: '编号', type: 'string' }] })

  await zhang.push(SAMPLES.map(([xy, lonLat], i) => {
    s.places[`sample point:${i}`] = lonLat
    return { layer: samples, row: s.id(`sample point:${i}`), at: s.at(-2, 10 + i), set: { geom: { type: 'Point', coordinates: xy }, no: `YP-${i + 1}`, depth: i * 0.5 } }
  }))
  await leader.push([
    { layer: lines, row: s.id('line of holes'), at: s.at(-2, 9), set: { geom: { type: 'LineString', coordinates: LINE }, no: 'P1' } },
    // Longitude and latitude in a layer in metres: next to the equator of its zone, thousands of kilometres off.
    { layer: samples, row: s.id('sample point:degrees'), at: s.at(-2, 9), set: { geom: { type: 'Point', coordinates: [115.9, 40] }, no: '坐标填错' } },
    { layer: claim, row: s.id('claim'), at: s.at(-6, 9), set: { geom: { type: 'Polygon', coordinates: [[[531607.285, 4426818.737], [536732.807, 4426841.726], [536706.024, 4432393.485], [531584.24, 4432370.489], [531607.285, 4426818.737]]] }, name: '西山铁矿' } },
    // The other way round: metres in a layer in degrees, which is nowhere on the earth.
    { layer: s.layers.points.id, row: s.id('point:metres'), at: s.at(-2, 9), set: { geom: { type: 'Point', coordinates: [662253.557, 4431258.647] }, no: 'D063', rock: '灰岩' } },
  ])
}
