// The patterns areas are filled with to say what rock they are of, as the phone draws them (RockPatterns.kt): by id, a tile
// [width] by [height] mm that repeats both ways, and what is drawn in it, in mm from its upper left corner, y down: a line
// through points, a dot or a ring { x, y, radius }, a patch. test/rocks.test.js holds them to
// protocol/testdata/styles/patterns.json. Drawn by us, copied from no standard's plates.
export const ROCKS = {
  conglomerate: { width: 6, height: 4.4, strokes: [{ line: [[2.5, 1.1], [2.366, 1.41], [2, 1.637], [1.5, 1.72], [1, 1.637], [0.634, 1.41], [0.5, 1.1], [0.634, 0.79], [1, 0.563], [1.5, 0.48], [2, 0.563], [2.366, 0.79], [2.5, 1.1]] }, { line: [[5.1, 0.9], [5.006, 1.15], [4.75, 1.333], [4.4, 1.4], [4.05, 1.333], [3.794, 1.15], [3.7, 0.9], [3.794, 0.65], [4.05, 0.467], [4.4, 0.4], [4.75, 0.467], [5.006, 0.65], [5.1, 0.9]] }, { line: [[3.95, 3.2], [3.823, 3.5], [3.475, 3.72], [3, 3.8], [2.525, 3.72], [2.177, 3.5], [2.05, 3.2], [2.177, 2.9], [2.525, 2.68], [3, 2.6], [3.475, 2.68], [3.823, 2.9], [3.95, 3.2]] }, { line: [[6.55, 3.1], [6.45, 3.375], [6.175, 3.576], [5.8, 3.65], [5.425, 3.576], [5.15, 3.375], [5.05, 3.1], [5.15, 2.825], [5.425, 2.624], [5.8, 2.55], [6.175, 2.624], [6.45, 2.825], [6.55, 3.1]] }, { dot: [3.05, 1.6, 0.17] }, { dot: [0.6, 2.4, 0.17] }, { dot: [4.5, 2.3, 0.17] }, { dot: [1.4, 3.9, 0.17] }] },
  breccia: { width: 6, height: 4.4, strokes: [{ line: [[0.6, 1.7], [1.5, 0.3], [2.4, 1.6], [0.6, 1.7]] }, { line: [[3.7, 0.4], [5.1, 0.6], [4.5, 1.8], [3.7, 0.4]] }, { line: [[2.2, 3.9], [2.9, 2.5], [3.9, 3.6], [2.2, 3.9]] }, { line: [[5.2, 2.6], [6.4, 3], [5.6, 4.1], [5.2, 2.6]] }, { dot: [3, 1.9, 0.17] }, { dot: [0.7, 2.9, 0.17] }, { dot: [4.6, 2.6, 0.17] }] },
  'coarse-sandstone': { width: 2.4, height: 2.4, strokes: [{ dot: [0.6, 0.6, 0.3] }, { dot: [1.8, 1.8, 0.3] }] },
  sandstone: { width: 1.8, height: 1.8, strokes: [{ dot: [0.45, 0.45, 0.19] }, { dot: [1.35, 1.35, 0.19] }] },
  'fine-sandstone': { width: 1.2, height: 1.2, strokes: [{ dot: [0.3, 0.3, 0.12] }, { dot: [0.9, 0.9, 0.12] }] },
  siltstone: { width: 4, height: 2.4, strokes: [{ dot: [0.4, 0.6, 0.13] }, { dot: [1, 0.6, 0.13] }, { line: [[1.7, 0.6], [3.4, 0.6]] }, { dot: [2.4, 1.8, 0.13] }, { dot: [3, 1.8, 0.13] }, { line: [[3.7, 1.8], [5.4, 1.8]] }] },
  mudstone: { width: 4, height: 2, strokes: [{ line: [[0.4, 0.5], [2.4, 0.5]] }, { line: [[2.4, 1.5], [4.4, 1.5]] }] },
  shale: { width: 4, height: 0.9, strokes: [{ line: [[0, 0.45], [4, 0.45]] }] },
  limestone: { width: 5, height: 3, strokes: [{ line: [[0, 0], [5, 0]] }, { line: [[0, 1.5], [5, 1.5]] }, { line: [[1.25, 0], [1.25, 1.5]] }, { line: [[3.75, 1.5], [3.75, 3]] }] },
  dolomite: { width: 5, height: 3, strokes: [{ line: [[0, 0], [5, 0]] }, { line: [[0, 1.5], [5, 1.5]] }, { line: [[1.6, 0], [0.9, 1.5]] }, { line: [[4.1, 1.5], [3.4, 3]] }] },
  marl: { width: 6, height: 3.6, strokes: [{ line: [[0, 0], [6, 0]] }, { line: [[0, 1.8], [6, 1.8]] }, { line: [[1.5, 0], [1.5, 1.8]] }, { line: [[4.5, 1.8], [4.5, 3.6]] }, { line: [[2.6, 0.9], [3.8, 0.9]] }, { line: [[-0.4, 2.7], [0.8, 2.7]] }] },
  chert: { width: 4, height: 2.4, strokes: [{ line: [[0, 0], [4, 0]] }, { line: [[0, 1.2], [4, 1.2]] }, { patch: [[0.8, 0.35], [1.9, 0.35], [1.9, 0.85], [0.8, 0.85]] }, { patch: [[2.8, 1.55], [3.9, 1.55], [3.9, 2.05], [2.8, 2.05]] }] },
  coal: { width: 2, height: 1, strokes: [{ patch: [[0, 0], [2, 0], [2, 0.72], [0, 0.72]] }] },
  evaporite: { width: 3.6, height: 3.6, strokes: [{ line: [[0, 0], [3.6, 3.6]] }, { line: [[0, 3.6], [3.6, 0]] }, { line: [[1.8, 0], [1.8, 3.6]] }] },
  granite: { width: 4.4, height: 4.4, strokes: [{ line: [[0.5, 1.1], [1.7, 1.1]] }, { line: [[1.1, 0.5], [1.1, 1.7]] }, { line: [[2.7, 3.3], [3.9, 3.3]] }, { line: [[3.3, 2.7], [3.3, 3.9]] }] },
  diorite: { width: 4.4, height: 4.4, strokes: [{ line: [[0.5, 0.8], [1.7, 0.8]] }, { line: [[1.1, 0.8], [1.1, 1.8]] }, { line: [[2.7, 3], [3.9, 3]] }, { line: [[3.3, 3], [3.3, 4]] }] },
  gabbro: { width: 4.4, height: 4.4, strokes: [{ line: [[0.5, 0.6], [1.7, 0.6], [1.7, 1.6]] }, { line: [[2.7, 2.8], [3.9, 2.8], [3.9, 3.8]] }, { dot: [1, 1.4, 0.17] }, { dot: [3.2, 3.6, 0.17] }] },
  ultramafic: { width: 4.4, height: 4.4, strokes: [{ line: [[0.5, 0.5], [1.7, 1.7]] }, { line: [[1.7, 0.5], [0.5, 1.7]] }, { line: [[2.7, 2.7], [3.9, 3.9]] }, { line: [[3.9, 2.7], [2.7, 3.9]] }] },
  basalt: { width: 4.4, height: 3.6, strokes: [{ line: [[0.5, 1.5], [0.5, 0.4], [1.8, 0.4]] }, { line: [[2.7, 3.3], [2.7, 2.2], [4, 2.2]] }] },
  andesite: { width: 4, height: 3.6, strokes: [{ line: [[0.45, 0.35], [1, 1.45], [1.55, 0.35]] }, { line: [[2.45, 2.15], [3, 3.25], [3.55, 2.15]] }] },
  rhyolite: { width: 5, height: 3.6, strokes: [{ line: [[0.4, 1.1], [0.9, 0.6], [1.5, 1.1], [2.1, 0.6], [2.6, 1.1]] }, { line: [[2.9, 2.9], [3.4, 2.4], [4, 2.9], [4.6, 2.4], [5.1, 2.9]] }, { dot: [3.8, 0.9, 0.17] }, { dot: [1.2, 2.7, 0.17] }] },
  tuff: { width: 4, height: 3.6, strokes: [{ line: [[0.58, 0.48], [1, 1.32], [1.42, 0.48]] }, { line: [[2.58, 2.28], [3, 3.12], [3.42, 2.28]] }, { dot: [2.6, 0.6, 0.17] }, { dot: [3.4, 1.2, 0.17] }, { dot: [0.6, 2.4, 0.17] }, { dot: [1.4, 3, 0.17] }] },
  slate: { width: 2, height: 2, strokes: [{ line: [[0, 2], [2, 0]] }, { line: [[0, 1], [1, 0]] }, { line: [[1, 2], [2, 1]] }] },
  phyllite: { width: 4, height: 1.5, strokes: [{ line: [[0, 0.75], [0.333, 0.875], [0.667, 0.967], [1, 1], [1.333, 0.967], [1.667, 0.875], [2, 0.75], [2.333, 0.625], [2.667, 0.533], [3, 0.5], [3.333, 0.533], [3.667, 0.625], [4, 0.75]] }] },
  schist: { width: 4.8, height: 2.6, strokes: [{ line: [[0.3, 0.8], [0.9, 0.4], [1.5, 0.9], [2.1, 0.5]] }, { line: [[2.7, 2.1], [3.3, 1.7], [3.9, 2.2], [4.5, 1.8]] }] },
  gneiss: { width: 4.8, height: 3, strokes: [{ line: [[0, 0.75], [0.4, 0.975], [0.8, 1.14], [1.2, 1.2], [1.6, 1.14], [2, 0.975], [2.4, 0.75], [2.8, 0.525], [3.2, 0.36], [3.6, 0.3], [4, 0.36], [4.4, 0.525], [4.8, 0.75]] }, { line: [[0.5, 2.1], [1.7, 2.1]] }, { line: [[2.9, 2.4], [4.1, 2.4]] }, { dot: [2.3, 2.2, 0.17] }] },
  marble: { width: 5, height: 4, strokes: [{ line: [[0, 0], [5, 0]] }, { line: [[0, 0.35], [5, 0.35]] }, { line: [[0, 2], [5, 2]] }, { line: [[0, 2.35], [5, 2.35]] }, { line: [[1.25, 0.35], [1.25, 2]] }, { line: [[3.75, 2.35], [3.75, 4]] }] },
  quartzite: { width: 3.6, height: 2.4, strokes: [{ line: [[0, 0], [3.6, 0]] }, { dot: [0.6, 0.8, 0.17] }, { dot: [1.8, 1.6, 0.17] }, { dot: [3, 0.8, 0.17] }] },
  gravel: { width: 4.4, height: 3.6, strokes: [{ ring: [1, 0.9, 0.55] }, { ring: [3.2, 2.7, 0.55] }, { ring: [2.8, 0.7, 0.32] }, { ring: [0.9, 2.7, 0.32] }] },
  sand: { width: 2.6, height: 2.6, strokes: [{ dot: [0.65, 0.65, 0.17] }, { dot: [1.95, 1.95, 0.17] }, { dot: [1.95, 0.4, 0.1] }, { dot: [0.65, 1.7, 0.1] }] },
  silt: { width: 3, height: 2.4, strokes: [{ line: [[0.75, 0.2], [0.75, 1]] }, { dot: [2.25, 0.6, 0.13] }, { line: [[2.25, 1.4], [2.25, 2.2]] }, { dot: [0.75, 1.8, 0.13] }] },
  clay: { width: 2.4, height: 2, strokes: [{ line: [[0, 2], [1.2, 0]] }, { line: [[1.2, 2], [2.4, 0]] }] },
  loess: { width: 2.4, height: 3.2, strokes: [{ line: [[0.6, 0.3], [0.6, 1.5]] }, { line: [[1.8, 1.9], [1.8, 3.1]] }] },
  peat: { width: 4, height: 2.4, strokes: [{ line: [[0.4, 0.8], [2, 0.8]] }, { line: [[0.8, 0.8], [0.6, 0.2]] }, { line: [[1.6, 0.8], [1.8, 0.2]] }, { line: [[2.4, 2], [4, 2]] }, { line: [[2.8, 2], [2.6, 1.4]] }, { line: [[3.6, 2], [3.8, 1.4]] }] },
  fill: { width: 4, height: 4, strokes: [{ line: [[0.4, 0.4], [1.6, 1.6]] }, { line: [[1.6, 0.4], [0.4, 1.6]] }, { line: [[2.6, 2.6], [3.4, 2.6], [3.4, 3.4], [2.6, 3.4], [2.6, 2.6]] }] },
  covered: { width: 6, height: 6, strokes: [{ line: [[0, 6], [6, 0]] }] },
}

// How wide the lines of a pattern are, in mm.
export const PATTERN_LINE = 0.16

// Everything that shows of pattern [rock] in one tile: its strokes, and what comes in from the tiles beside it, each as a
// stroke and how far to move it: [stroke, dx, dy].
export function tileOf(rock) {
  const around = [-1, 0, 1]
  return around.flatMap((i) => around.flatMap((j) => rock.strokes.map((s) => [s, i * rock.width, j * rock.height])))
}
