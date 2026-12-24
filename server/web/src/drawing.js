// The team's layers on a MapLibre map, as the phone draws them (MapLayers.kt): all areas under all lines under all points,
// each kind with the layer at the top of the list on top, then attitude symbols, then labels.
import { anchorsOf } from './labels.js'
import { attitudeName, attitudeReach, marksName, marksWidth, patternName, pictureOf, RIM, shapeName } from './pictures.js'
import { drawable, placeOf } from './places.js'
import { attitudeOf, css, DASHES, haloOf, labelOf, lookOf, rightOf } from './style.js'

// What is drawn goes under the first of these that comes after it.
const SHELVES = ['areas', 'lines', 'marked', 'points', 'symbols', 'labels']
// The browser's own fonts, with no font files to fetch; MapLibre takes the weight from the first name, which need not be
// a font there is.
const FONT = ['Bold', 'system-ui', 'PingFang SC', 'Microsoft YaHei', 'Noto Sans CJK SC', 'sans-serif']
const FRESH = '#ffeb3b'
const PICKED = '#00e5ff'

const none = { type: 'FeatureCollection', features: [] }
const isKind = (kind) => ['==', ['geometry-type'], kind]
// The geometry types of MapLibre's filters leave Multi out of the name.
const notPoint = ['!=', ['geometry-type'], 'Point']

export class Drawing {
  constructor(map) {
    this.map = map
    this.done = {} // what each layer's sources were made from, by layer id
    this.order = ''
    map.setMissingStyleImageResolver(async (name) => {
      const picture = pictureOf(name, Math.min(3, Math.max(1, window.devicePixelRatio || 1)))
      if (picture && !map.hasImage(name)) map.addImage(name, picture.image, picture.options)
    })
    for (const shelf of SHELVES) map.addLayer({ id: `shelf-${shelf}`, type: 'background', layout: { visibility: 'none' } })
    // Rows that stand out for a while (just come in) or until another is chosen, in a band behind them.
    for (const [id, color] of [['fresh', FRESH], ['picked', PICKED]]) {
      map.addSource(id, { type: 'geojson', data: none })
      map.addLayer({ id: `${id}-line`, type: 'line', source: id, filter: notPoint, layout: { 'line-join': 'round', 'line-cap': 'round' }, paint: { 'line-color': color, 'line-width': ['+', ['get', 'width'], 8], 'line-opacity': 0.8 } }, 'shelf-lines')
      map.addLayer({ id: `${id}-point`, type: 'circle', source: id, filter: isKind('Point'), paint: { 'circle-color': color, 'circle-radius': ['+', ['get', 'size'], 7], 'circle-stroke-color': '#1a1c1e', 'circle-stroke-width': 1 } }, 'shelf-marked')
    }
    // Line labels lie along their lines; turning the map must not leave them upside down.
    map.on('rotate', () => this.turn())
  }

  // Brings the map up to date: [shown] are the team's layers, the top one first, with their [styles] by id and the [rows]
  // of each to draw, the same array as before when they are the same; those whose [visible] is false are hidden.
  update(shown, styles, rows, visible) {
    const drawn = shown.filter(drawable)
    for (const layer of drawn) {
      const own = rows[layer.id]
      const style = styles[layer.id]
      const was = this.done[layer.id]
      if (was?.rows !== own || was.style !== style) {
        const { features, labels, symbols } = featuresOf(layer, own, style)
        this.source(`layer-${layer.id}`, features)
        this.source(`labels-${layer.id}`, labels)
        this.source(`symbols-${layer.id}`, symbols)
        if (was?.style !== style) {
          this.remove(layer.id)
          this.add(layer.id, style)
          this.order = ''
        }
        this.done[layer.id] = { rows: own, style }
      }
      const visibility = visible[layer.id] === false ? 'none' : 'visible'
      for (const id of this.layersOf(layer.id)) if (this.map.getLayoutProperty(id, 'visibility') !== visibility) this.map.setLayoutProperty(id, 'visibility', visibility)
    }
    // Layers gone (deleted, or no longer this member's to see) leave the map.
    const keep = new Set(drawn.map((l) => l.id))
    for (const id of Object.keys(this.done)) {
      if (keep.has(id)) continue
      this.remove(id)
      for (const s of ['layer', 'labels', 'symbols']) this.map.removeSource(`${s}-${id}`)
      delete this.done[id]
    }
    const order = drawn.map((l) => l.id).join()
    if (order !== this.order) {
      this.order = order
      for (const l of [...drawn].reverse()) for (const [id, shelf] of this.pieces(l.id)) if (this.map.getLayer(id)) this.map.moveLayer(id, `shelf-${shelf}`)
      this.turn()
    }
  }

  // Makes the rows [ids] stand out: [name] is 'fresh' or 'picked'.
  mark(name, team, ids, styles, visible) {
    const features = ids.flatMap((id) => {
      const row = team.rows[id]
      const layer = row && !row.deleted && team.layers[row.layer]
      const style = layer && styles[layer.id]
      const geometry = style && visible[layer.id] !== false && drawable(layer) && placeOf(layer, row)
      if (!geometry) return []
      const { size, width, shape } = lookOf(style, style.classOf(row.fields))
      return [{ type: 'Feature', geometry, properties: { size: size * rightOf(shape), width } }]
    })
    this.source(name, features)
  }

  source(id, features) {
    const data = features.length ? { type: 'FeatureCollection', features } : none
    const source = this.map.getSource(id)
    if (source) source.setData(data)
    else this.map.addSource(id, { type: 'geojson', data })
  }

  pieces(id) {
    return [
      [`area-${id}`, 'areas'], [`pattern-${id}`, 'areas'], [`line-${id}`, 'lines'], [`dash-${id}`, 'lines'], [`marks-${id}`, 'lines'], [`point-${id}`, 'points'], [`shape-${id}`, 'points'], [`symbol-${id}`, 'symbols'],
      [`name-${id}`, 'labels'], [`name-line-${id}`, 'labels'], [`name-area-${id}`, 'labels'],
    ]
  }

  layersOf(id) {
    return this.pieces(id).map(([name]) => name).filter((name) => this.map.getLayer(name))
  }

  remove(id) {
    for (const name of this.layersOf(id)) this.map.removeLayer(name)
  }

  add(id, style) {
    const source = `layer-${id}`
    const minzoom = style.zoom
    const color = ['get', 'color']
    this.map.addLayer({ id: `area-${id}`, type: 'fill', source, minzoom, filter: isKind('Polygon'), paint: { 'fill-color': color, 'fill-opacity': style.fill } })
    const looks = [null, ...style.classes.keys()].map((place) => lookOf(style, place))
    // A rock's pattern over the colour; teeth and the like as a line of their own, as wide as they reach.
    if (looks.some(patternName)) this.map.addLayer({ id: `pattern-${id}`, type: 'fill', source, minzoom, filter: ['all', isKind('Polygon'), ['has', 'pattern']], paint: { 'fill-pattern': ['image', ['get', 'pattern']] } })
    this.map.addLayer({ id: `line-${id}`, type: 'line', source, minzoom, filter: ['all', notPoint, ['!', ['has', 'dash']]], layout: { 'line-join': 'round', 'line-cap': 'round' }, paint: { 'line-color': ['get', 'edge'], 'line-width': ['get', 'width'] } })
    if (looks.some((l) => l.line !== 'solid')) {
      const kinds = Object.entries(DASHES).filter(([, pattern]) => pattern.length)
      this.map.addLayer({
        id: `dash-${id}`, type: 'line', source, minzoom, filter: ['all', notPoint, ['has', 'dash']], layout: { 'line-join': 'round', 'line-cap': 'butt' },
        paint: { 'line-color': ['get', 'edge'], 'line-width': ['get', 'width'], 'line-dasharray': ['match', ['get', 'dash'], ...kinds.flatMap(([kind, pattern]) => [kind, ['literal', pattern]]), ['literal', DASHES.dash]] },
      })
    }
    if (looks.some(marksName)) this.map.addLayer({ id: `marks-${id}`, type: 'line', source, minzoom, filter: ['all', isKind('LineString'), ['has', 'marks']], paint: { 'line-pattern': ['image', ['get', 'marks']], 'line-width': ['get', 'reach'] } })
    if (looks.some((l) => l.shape === 'circle')) {
      this.map.addLayer({
        id: `point-${id}`, type: 'circle', source, minzoom, filter: ['all', isKind('Point'), ['!', ['has', 'symbol']], ['!', ['has', 'shape']]],
        paint: { 'circle-color': color, 'circle-radius': ['get', 'size'], 'circle-stroke-color': ['get', 'rim'], 'circle-stroke-width': RIM },
      })
    }
    if (looks.some((l) => l.shape !== 'circle')) {
      this.map.addLayer({
        id: `shape-${id}`, type: 'symbol', source, minzoom, filter: ['has', 'shape'],
        layout: { 'icon-image': ['get', 'shape'], 'icon-allow-overlap': true, 'icon-ignore-placement': true, 'symbol-z-order': 'source' },
      })
    }
    if (style.attitude) {
      this.map.addLayer({
        id: `symbol-${id}`, type: 'symbol', source: `symbols-${id}`, minzoom,
        layout: { 'icon-image': ['get', 'symbol'], 'icon-rotation-alignment': 'map', 'icon-allow-overlap': true, 'icon-ignore-placement': true },
      })
    }
    if (!style.label && !style.labelText) return
    const paint = { 'text-color': css(style.labelColor), 'text-halo-color': css(style.labelHalo ?? haloOf(style.labelColor)), 'text-halo-width': 1.5 }
    // In ems, as MapLibre moves a text; along its line for a line's.
    const moved = style.labelOffset.map((n) => n / style.labelSize)
    const layout = { 'text-field': ['get', 'label'], 'text-font': FONT, 'text-size': style.labelSize, 'text-max-width': 1000, 'text-padding': 2 }
    const from = Math.max(minzoom, style.labelZoom)
    this.map.addLayer({ id: `name-${id}`, type: 'symbol', source, minzoom: from, filter: ['all', isKind('Point'), ['has', 'label']], layout: { ...layout, 'text-anchor': 'left', 'text-offset': ['get', 'offset'] }, paint })
    this.map.addLayer({ id: `name-line-${id}`, type: 'symbol', source: `labels-${id}`, minzoom: from, filter: ['==', ['get', 'kind'], 'line'], layout: { ...layout, 'text-offset': moved, 'text-rotation-alignment': 'map', 'text-rotate': ['get', 'rotate'] }, paint })
    this.map.addLayer({ id: `name-area-${id}`, type: 'symbol', source: `labels-${id}`, minzoom: from, filter: ['==', ['get', 'kind'], 'area'], layout: { ...layout, 'text-offset': moved }, paint })
  }

  turn() {
    const bearing = this.map.getBearing()
    const onScreen = ['-', ['%', ['+', ['-', ['get', 'rotate'], bearing], 540], 360], 180]
    const rotate = ['case', ['>', ['abs', onScreen], 90], ['+', ['get', 'rotate'], 180], ['get', 'rotate']]
    for (const id of Object.keys(this.done)) if (this.map.getLayer(`name-line-${id}`)) this.map.setLayoutProperty(`name-line-${id}`, 'text-rotate', rotate)
  }

  // The row drawn at [point] of the map, the topmost within a few pixels: points before lines before areas; null for none.
  rowAt(point) {
    const layers = Object.keys(this.done).flatMap((id) => this.layersOf(id))
    const box = [[point.x - 4, point.y - 4], [point.x + 4, point.y + 4]]
    const found = this.map.queryRenderedFeatures(box, { layers })
    // An area only where the pointer really is, not beside it.
    const exact = new Set(this.map.queryRenderedFeatures(point, { layers }).filter((f) => f.layer.type === 'fill').map((f) => f.properties.row))
    return found.find((f) => f.layer.type !== 'fill' || exact.has(f.properties.row))?.properties.row ?? null
  }
}

// What a layer puts on the map: its rows in their colours and sizes, the labels of its lines and areas, and the attitude
// symbols, as features.
function featuresOf(layer, rows, style) {
  const [features, labels, symbols] = [[], [], []]
  for (const row of rows) {
    const geometry = placeOf(layer, row)
    if (!geometry) continue
    const look = lookOf(style, style.classOf(row.fields))
    const { color, size, width, shape, line, stroke } = look
    const properties = { row: row.id, color: css(color), size, width }
    const point = /Point$/.test(geometry.type)
    const area = /Polygon$/.test(geometry.type)
    if (point) properties.rim = css(stroke ?? '#ffffff')
    else {
      properties.edge = css((area && stroke) || color)
      if (line !== 'solid') properties.dash = line
      const [pattern, marks] = [area && patternName(look), !area && marksName(look)]
      if (pattern) properties.pattern = pattern
      if (marks) Object.assign(properties, { marks, reach: marksWidth(width) })
    }
    const label = labelOf(style, row.fields)
    const attitude = geometry.type === 'Point' ? attitudeOf(style, row.fields) : null
    if (attitude) {
      properties.symbol = attitudeName(attitude, color)
      symbols.push({ type: 'Feature', geometry, properties: { row: row.id, symbol: properties.symbol } })
    } else if (point && shape !== 'circle') properties.shape = shapeName(shape, size, color, stroke)
    if (label && point) {
      properties.label = label
      // Just right of the point, however big it is, or of its attitude symbol; in ems.
      properties.offset = [((attitude ? attitudeReach(attitude.direction) + 3 : size * rightOf(shape) + RIM + 2) + style.labelOffset[0]) / style.labelSize, style.labelOffset[1] / style.labelSize]
    } else if (label) {
      for (const { at, rotate, kind } of anchorsOf(geometry)) labels.push({ type: 'Feature', geometry: { type: 'Point', coordinates: at }, properties: { row: row.id, label, rotate, kind } })
    }
    features.push({ type: 'Feature', geometry, properties })
  }
  return { features, labels, symbols }
}
