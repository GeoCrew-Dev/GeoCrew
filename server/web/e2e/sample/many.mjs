// A layer as big as an import can be: a hundred thousand points, made quickly. Only for the walk that scrolls it.
import { addLayer } from './layers.mjs'

export const MANY = 100_000

export async function many(s) {
  s.layers = {}
  const layer = await addLayer(s, 'many', {
    name: '十万个点', geometry_type: 'Point', crs: 'EPSG:4490', order: 0,
    fields: [{ id: 'no', name: '编号', type: 'string' }, { id: 'h', name: '高程', type: 'real' }, { id: 'kind', name: '类型', type: 'string' }],
    style: { kind: 'categorized', color: '#757575', size: 4, field: '类型', label: '编号', classes: [{ value: '泉', color: '#1e88e5' }, { value: '井', color: '#43a047' }] },
  })
  const hex = (n, width) => n.toString(16).padStart(width, '0')
  const team = Math.floor(Math.random() * 2 ** 32)
  const rows = Array.from({ length: MANY }, (_, i) => ({
    layer, row: `${hex(team, 8)}-0000-4000-8000-${hex(i, 12)}`,
    set: { geom: { type: 'Point', coordinates: [115 + (i % 400) * 0.002, 39.5 + Math.floor(i / 400) * 0.002] }, no: `P${i}`, h: ((i * 7919) % 100000) / 10, kind: ['泉', '井', '洞'][i % 3] },
  }))
  await s.people.li.push(rows)
}
