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

  // The newer keys: a kind of line, a width and a colour round it for each class; labels worked out, moved, in a halo of their own.
  await addLayer(s, 'kinds', {
    name: '界线类型', geometry_type: 'LineString', crs, order: 5, fields: [{ id: 'k', name: '类型', type: 'string' }],
    style: { kind: 'categorized', color: '#00897b', width: 3, field: '类型', label: '', classes: [
      { value: '推测', color: '#00897b', line: 'dash' }, { value: '隐伏', color: '#00897b', line: 'dot' }, { value: '国界', color: '#d81b60', line: 'dash_dot', width: 6 }] },
  })
  for (const [i, k] of ['实测', '推测', '隐伏', '国界'].entries()) put('kinds', `kind:${i}`, line([X, Y - 0.036 - i * 0.003], [X + 0.02, Y - 0.036 - i * 0.003]), { k })
  await addLayer(s, 'plots', {
    name: '勘查区块', geometry_type: 'Polygon', crs, order: 6, fields: [{ id: 'n', name: '编号', type: 'string' }, { id: 'a', name: '公顷', type: 'real' }],
    style: { kind: 'single', color: '#fb8c00', width: 3, line: 'dash', stroke: '#d81b60', fill: 0.4, label_expr: '"编号" || \' · \' || "公顷" || \' 公顷\'', label_halo: '#1e88e5', label_offset: [0, 20] },
  })
  put('plots', 'plot:1', { type: 'Polygon', coordinates: [box(X + 0.024, Y - 0.045)] }, { n: 'K-1', a: 12.5 })
  await addLayer(s, 'mixed', {
    name: '各类工程', geometry_type: 'Point', crs, order: 7, fields: [{ id: 'n', name: '编号', type: 'string' }, { id: 'k', name: '类型', type: 'string' }],
    style: { kind: 'categorized', color: '#616161', size: 6, field: '类型', label: '编号', label_expr: "strftime('%Y', 'now')", stroke: '#000000', classes: [
      { value: '钻孔', color: '#e53935', size: 12 }, { value: '探槽', color: '#43a047', shape: 'square', size: 10, stroke: '#1e88e5' }, { value: '老硐', color: '#8e24aa', shape: 'triangle', size: 10, stroke: '#00000000' }] },
  })
  for (const [i, k] of ['钻孔', '探槽', '老硐', '其他'].entries()) put('mixed', `work:${i}`, point(X + 0.036 + i * 0.004, Y - 0.04), { n: `G${i + 1}`, k })

  // What rock an area is of, and what a line is: patterns and marks, a class with others than its layer or with none.
  await addLayer(s, 'units', {
    name: '地层单位', geometry_type: 'Polygon', crs, order: 8, fields: [{ id: 'u', name: '岩性', type: 'string' }],
    style: { kind: 'categorized', color: '#1e88e5', width: 1.5, fill: 0.2, field: '岩性', pattern: 'limestone', label: '', classes: [
      { value: '页岩', color: '#6d4c41', pattern: 'shale' }, { value: '花岗岩', color: '#d81b60', pattern: 'granite', stroke: '#000000' },
      { value: '砾岩', color: '#fb8c00', pattern: 'conglomerate' }, { value: '煤', color: '#424242', pattern: 'coal' },
      { value: '待查', color: '#43a047', pattern: 'none' }, { value: '以后才有的', color: '#8e24aa', pattern: 'of-a-later-version' }] },
  })
  const holed = { type: 'Polygon', coordinates: [box(X, Y - 0.07), [[X + 0.003, Y - 0.067], [X + 0.005, Y - 0.067], [X + 0.005, Y - 0.065], [X + 0.003, Y - 0.065], [X + 0.003, Y - 0.067]]] }
  put('units', 'unit:0', holed, { u: '灰岩' })
  for (const [i, u] of ['页岩', '花岗岩', '砾岩', '煤', '待查', '以后才有的'].entries()) put('units', `unit:${i + 1}`, { type: 'Polygon', coordinates: [box(X + (i + 1) * 0.009, Y - 0.07)] }, { u })
  await addLayer(s, 'marked', {
    name: '构造线', geometry_type: 'LineString', crs, order: 9, fields: [{ id: 'k', name: '性质', type: 'string' }],
    style: { kind: 'categorized', color: '#c62828', width: 2, field: '性质', mark: 'thrust', label: '', classes: [
      { value: '逆断层，画在左边', color: '#c62828', mark_left: true }, { value: '正断层', color: '#1565c0', mark: 'normal' }, { value: '左行', color: '#2e7d32', mark: 'left_slip' },
      { value: '右行', color: '#2e7d32', mark: 'right_slip' }, { value: '不整合', color: '#6a1b9a', mark: 'unconformity', width: 5 }, { value: '不知道', color: '#616161', mark: 'none' }] },
  })
  for (const [i, k] of ['逆断层', '逆断层，画在左边', '正断层', '左行', '右行', '不整合', '不知道'].entries()) put('marked', `mark:${i}`, line([X, Y - 0.075 - i * 0.003], [X + 0.02, Y - 0.075 - i * 0.003]), { k })
  put('marked', 'mark:back', line([X + 0.05, Y - 0.075], [X + 0.03, Y - 0.075]), { k: '逆断层' })
  put('marked', 'mark:bent', line([X + 0.03, Y - 0.08], [X + 0.036, Y - 0.092], [X + 0.042, Y - 0.08], [X + 0.05, Y - 0.092]), { k: '逆断层' })

  await li.push(rows)
}
