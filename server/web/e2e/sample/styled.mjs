// Layers in every style a phone can give one (ADR 0006), side by side: for the styles walk, not part of the usual team.
import { addLayer } from './layers.mjs'

const X = 115.9
const Y = 40.0

export async function styled(s) {
  s.layers = {}
  const { li } = s.people
  const rows = []
  const put = (layer, key, geom, set) => rows.push({ layer: s.layers[layer].id, row: s.id(key), at: s.at(-1, 10), set: { geom, ...set } })
  const point = (x, y) => ({ type: 'Point', coordinates: [x, y] })
  const crs = 'EPSG:4490'

  // One row of points for each shape, the first four sizes of it.
  for (const [i, shape] of ['circle', 'square', 'triangle', 'diamond', 'cross'].entries()) {
    await addLayer(s, shape, {
      name: `形状 ${shape}`, geometry_type: 'Point', crs, order: 10 + i, fields: [{ id: 'k', name: '类', type: 'string' }],
      style: { kind: 'categorized', color: '#8e24aa', size: 8, shape, field: '类', label: '', classes: [{ value: '小', color: '#1e88e5', scale: 0.6 }, { value: '大', color: '#e53935', scale: 2 }, { value: '半透明', color: '#43a04780' }] },
    })
    for (const [n, k] of ['小', '中', '大', '半透明'].entries()) put(shape, `${shape}:${k}`, point(X + n * 0.004, Y + 0.03 - i * 0.004), { k })
  }

  // By rules, on the text field assays come in; one rule names a field that has gone, one only the phone can work out.
  await addLayer(s, 'rules', {
    name: '化验结果', geometry_type: 'Point', crs, order: 1,
    fields: [{ id: 'no', name: '样号', type: 'string' }, { id: 'au', name: 'Au', type: 'string' }, { id: 'day', name: '日期', type: 'date' }],
    style: {
      kind: 'rules', color: '#9e9e9e', size: 7, label: 'Au', label_color: '#000000', label_size: 17,
      rules: [
        { where: '(CAST(trim("Au") AS REAL) = trim("Au") AND CAST(trim("Au") AS REAL) > 3)', color: '#d81b60', scale: 1.5, name: '达到边界品位' },
        { where: '"没有了" = 1', color: '#1e88e5' },
        { where: `date("日期") > date('now')`, color: '#fb8c00' },
        { where: '"Au" LIKE \'%<%\' ESCAPE \'\\\'', color: '#00897b' },
      ],
    },
  })
  for (const [i, au] of ['5.2', '<0.05', '1.1', '未检出', null].entries()) put('rules', `assay:${i}`, point(X + 0.02 + i * 0.005, Y + 0.028), { no: `H${i + 1}`, au })

  // Attitudes: one toward each quarter, a level bed, one without a dip.
  await addLayer(s, 'attitudes', {
    name: '产状点', geometry_type: 'Point', crs, order: 2,
    fields: [{ id: 'no', name: '点名', type: 'string' }, { id: 'dd', name: '倾向', type: 'integer' }, { id: 'd', name: '倾角', type: 'integer' }],
    style: { kind: 'single', color: '#6a1b9a', attitude: true },
  })
  for (const [i, [dd, d]] of [[45, 30], [135, 60], [225, 5], [315, 85], [null, 0], [90, null]].entries()) put('attitudes', `attitude:${i}`, point(X + 0.02 + i * 0.004, Y + 0.02), { no: `D${i + 1}`, dd, d })

  // Lines by category, labelled along them: up, down, bent, long enough for its label to come again.
  await addLayer(s, 'faults', {
    name: '断层', geometry_type: 'LineString', crs, order: 3,
    fields: [{ id: 'name', name: '名称', type: 'string' }, { id: 'kind', name: '性质', type: 'string' }],
    style: { kind: 'categorized', color: '#616161', width: 2, field: '性质', classes: [{ value: '逆断层', color: '#d81b60', scale: 2 }, { value: '正断层', color: '#1e88e5' }] },
  })
  const line = (...c) => ({ type: 'LineString', coordinates: c })
  put('faults', 'fault:1', line([X, Y - 0.002], [X + 0.012, Y + 0.008]), { name: 'F1 从左到右', kind: '逆断层' })
  put('faults', 'fault:2', line([X + 0.03, Y - 0.002], [X + 0.015, Y + 0.008]), { name: 'F2 从右到左', kind: '正断层' })
  put('faults', 'fault:3', line([X - 0.005, Y - 0.006], [X + 0.03, Y - 0.006], [X + 0.05, Y - 0.004]), { name: 'F3 很长', kind: null })

  // Areas by ranges: in each range, on a bound, past the last, without a number; one bent round, whose middle is outside it.
  await addLayer(s, 'zones', {
    name: '富水性分区', geometry_type: 'Polygon', crs, order: 4,
    fields: [{ id: 'name', name: '名称', type: 'string' }, { id: 'q', name: '涌水量', type: 'real' }],
    style: { kind: 'graduated', color: '#bdbdbd', width: 1.5, fill: 0.5, field: '涌水量', ranges: [{ from: 0, to: 10, color: '#bbdefb' }, { from: 10, to: 100, color: '#42a5f5' }, { from: 100, to: 1000, color: '#0d47a1' }] },
  })
  const box = (x, y) => [[x, y], [x + 0.008, y], [x + 0.008, y + 0.008], [x, y + 0.008], [x, y]]
  for (const [i, q] of [3, 10, 1000, 1000.5, null].entries()) put('zones', `zone:${i}`, { type: 'Polygon', coordinates: [box(X + i * 0.01, Y - 0.02)] }, { name: `Ⅰ-${i + 1}`, q })
  put('zones', 'zone:bent', { type: 'Polygon', coordinates: [[[X, Y - 0.03], [X + 0.04, Y - 0.03], [X + 0.04, Y - 0.022], [X + 0.037, Y - 0.022], [X + 0.037, Y - 0.028], [X, Y - 0.028], [X, Y - 0.03]]] }, { name: '弯的', q: 50 })

  // Shown only closer in, and labels only closer still.
  await addLayer(s, 'details', {
    name: '节理测点', geometry_type: 'Point', crs, order: 0, fields: [{ id: 'no', name: '点名', type: 'string' }],
    style: { kind: 'single', color: '#ff6f00', zoom: 14, label_zoom: 14 },
  })
  for (let i = 0; i < 6; i++) put('details', `detail:${i}`, point(X + 0.045 + (i % 3) * 0.002, Y + 0.004 + Math.floor(i / 3) * 0.002), { no: `J${i + 1}` })

  await li.push(rows)
}
