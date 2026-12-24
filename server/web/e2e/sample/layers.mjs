// The team's layers and rows: a made-up area near 40.0° N, 115.9° E, surveyed over the last seven days. Besides tidy rows
// there are the awkward ones real data has: a point far away, rows without a place or a value, text where a number was
// meant, an area with a hole and one in two parts, a line that turns back, a deleted row, a layer with nothing in it.
export const ROCKS = ['花岗岩', '灰岩', '砂岩', '页岩']
const CENTRE = [115.9, 40.0]

const lithology = { id: 'rock', name: '岩性', type: 'string', options: ROCKS }

export const LAYERS = {
  points: {
    name: '地质点', geometry_type: 'Point', crs: 'EPSG:4490', order: 5,
    fields: [
      { id: 'no', name: '点号', type: 'string' }, lithology,
      { id: 'dipdir', name: '倾向', type: 'integer' }, { id: 'dip', name: '倾角', type: 'integer' },
      { id: 'day', name: '日期', type: 'date' }, { id: 'note', name: '描述', type: 'string' },
    ],
    style: {
      kind: 'categorized', color: '#757575', size: 6, field: '岩性', label: '点号',
      classes: [{ value: '花岗岩', color: '#e53935' }, { value: '灰岩', color: '#1e88e5' }, { value: '砂岩', color: '#fdd835' }, { value: '页岩', color: '#43a047' }],
    },
  },
  bounds: {
    name: '地层界线', geometry_type: 'LineString', crs: 'EPSG:4490', order: 3,
    fields: [{ id: 'kind', name: '类型', type: 'string', options: ['实测', '推测'] }, { id: 'name', name: '名称', type: 'string' }],
    style: { kind: 'single', color: '#6d4c41', width: 3 },
  },
  units: {
    name: '岩性分区', geometry_type: 'MultiPolygon', crs: 'EPSG:4490', order: 1,
    fields: [{ id: 'code', name: '代号', type: 'string' }, { id: 'thick', name: '厚度', type: 'real' }],
    style: {
      kind: 'graduated', color: '#90a4ae', width: 2, fill: 0.35, field: '厚度', label: '代号',
      ranges: [{ from: 0, to: 50, color: '#fff59d' }, { from: 50, to: 120, color: '#ffb74d' }, { from: 120, to: 400, color: '#c62828' }],
    },
  },
  table: {
    name: '样品登记', geometry_type: 'None', crs: 'EPSG:4490', order: 6,
    fields: [{ id: 'no', name: '样品号', type: 'string' }, { id: 'weight', name: '重量（kg）', type: 'real' }, { id: 'sent', name: '已送检', type: 'boolean' }],
  },
  empty: { name: '钻孔', geometry_type: 'Point', crs: 'EPSG:4490', order: 7, fields: [{ id: 'no', name: '孔号', type: 'string' }] },
}

// A number in 0..1 that is the same on every run.
export function steady(i, salt = 0) {
  const x = Math.sin(i * 12.9898 + salt * 78.233) * 43758.5453
  return x - Math.floor(x)
}

// Makes [def] a shared layer and remembers its id under [key]; later parts of the sample add layers of their own so.
export async function addLayer(s, key, def) {
  const id = s.id(`layer:${key}`)
  s.layers[key] = { ...def, id }
  await s.people.leader.call('POST', '/layers', { ...def, id })
  return id
}

export async function layers(s) {
  s.layers = {}
  // Where each tidy point is, by its name: s.places['point:3'].
  s.places = {}
  for (const [key, def] of Object.entries(LAYERS)) await addLayer(s, key, def)

  const crew = ['li', 'zhang', 'zhao']
  const rows = { leader: [], li: [], zhang: [], zhao: [] }
  const points = s.layers.points.id
  for (let i = 0; i < 60; i++) {
    const day = Math.floor(i / 9)
    const at = s.at(day - 6, 9 + (i % 9))
    const rock = ROCKS[Math.floor(steady(i, 1) * 4)]
    s.places[`point:${i}`] = [CENTRE[0] + (steady(i, 2) - 0.5) * 0.06, CENTRE[1] + (steady(i, 3) - 0.5) * 0.04]
    rows[crew[i % 3]].push({
      layer: points, row: s.id(`point:${i}`), at,
      set: {
        geom: { type: 'Point', coordinates: s.places[`point:${i}`] },
        no: `D${String(i + 1).padStart(3, '0')}`, rock, dipdir: Math.floor(steady(i, 4) * 360), dip: 10 + Math.floor(steady(i, 5) * 70),
        day: s.day(at), note: i % 4 ? null : `${rock}，层理清楚，节理发育`,
      },
    })
  }
  rows.li.push(
    { layer: points, row: s.id('point:far'), at: s.at(-1, 18), set: { geom: { type: 'Point', coordinates: [0, 0] }, no: 'D061', rock: '花岗岩', note: '没定上位就存了' } },
    { layer: points, row: s.id('point:nowhere'), at: s.at(-1, 18), set: { geom: null, no: 'D062', rock: null, dipdir: null } },
    { layer: points, row: s.id('point:odd'), at: s.at(-1, 17), set: { geom: { type: 'Point', coordinates: [115.905, 40.012] }, no: '10', rock: '安山岩（没有这一类）', note: '<b>不是网页</b> & "引号"\n第二行' } },
  )
  rows.zhang.push({ layer: points, row: s.id('point:gone'), at: s.at(-2, 10), set: { geom: { type: 'Point', coordinates: [115.91, 40.01] }, no: '删掉的点' } })

  const line = (...c) => ({ type: 'LineString', coordinates: c })
  rows.zhao.push(
    { layer: s.layers.bounds.id, row: s.id('line:1'), at: s.at(-5, 15), set: { geom: line([115.872, 40.018], [115.885, 40.012], [115.897, 40.015], [115.912, 40.006], [115.928, 40.01]), kind: '实测', name: 'O/C 界线' } },
    // It turns back on itself.
    { layer: s.layers.bounds.id, row: s.id('line:2'), at: s.at(-3, 15), set: { geom: line([115.88, 39.985], [115.9, 39.992], [115.915, 39.984], [115.908, 39.98], [115.898, 39.986]), kind: '推测', name: null } },
  )
  const box = (x, y, w, h) => [[x, y], [x + w, y + h * 0.1], [x + w * 0.95, y + h], [x + w * 0.4, y + h * 0.9], [x, y + h], [x, y]]
  rows.leader.push(
    { layer: s.layers.units.id, row: s.id('unit:hole'), at: s.at(-4, 11), set: { geom: { type: 'MultiPolygon', coordinates: [[box(115.872, 39.995, 0.03, 0.022), box(115.88, 40.001, 0.008, 0.007).reverse()]] }, code: 'O₁', thick: 85.5 } },
    { layer: s.layers.units.id, row: s.id('unit:two'), at: s.at(-4, 12), set: { geom: { type: 'MultiPolygon', coordinates: [[box(115.906, 39.998, 0.012, 0.014)], [box(115.92, 40.0, 0.008, 0.012)]] }, code: 'C₂', thick: 32 } },
    { layer: s.layers.units.id, row: s.id('unit:none'), at: s.at(-4, 13), set: { geom: { type: 'MultiPolygon', coordinates: [[box(115.89, 39.981, 0.02, 0.01)]] }, code: 'γ', thick: null } },
  )
  for (let i = 0; i < 12; i++) {
    rows.leader.push({ layer: s.layers.table.id, row: s.id(`sample:${i}`), at: s.at(-1, 20), set: { no: `YP-${i + 1}`, weight: i === 5 ? null : Math.round(steady(i, 6) * 50) / 10, sent: i % 3 === 0 } })
  }
  for (const [who, changes] of Object.entries(rows)) await s.people[who].push(changes)
  await s.people.zhang.push([{ layer: points, row: s.id('point:gone'), base_seq: 1e9, delete: true }])
}
