// The work every engine is given: plain ES2020, so that each can run it. Returns numbers, for all to agree.
(function () {
  const now = Date.now
  const timed = (f) => { const t = now(); const v = f(); return { ms: now() - t, v: Math.round(v * 1e6) / 1e6 } }
  let seed = 7
  const rnd = () => (seed = (seed * 16807) % 2147483647) / 2147483647
  // What plugins mostly do: look through features and text.
  const rows = timed(() => {
    const names = ['花岗岩', '灰岩', '砂岩', '片麻岩']
    const list = []
    for (let i = 0; i < 20000; i++) list.push({ id: 'r' + i, lithology: names[Math.floor(rnd() * 4)], dip: Math.floor(rnd() * 100), note: '第' + i + '点' })
    const by = {}
    for (const r of JSON.parse(JSON.stringify(list))) if (r.dip <= 90 && /5点$/.test(r.note)) by[r.lithology] = (by[r.lithology] || 0) + 1
    return Object.keys(by).sort().reduce((n, k) => n * 31 + by[k], 0) % 1e9
  })
  // What the built-in tools are to do instead: inverse distances from 200 points onto 100 x 100 cells.
  const grid = timed(() => {
    const p = []
    for (let i = 0; i < 200; i++) p.push([rnd() * 100, rnd() * 100, rnd()])
    let sum = 0
    for (let y = 0; y < 100; y++) for (let x = 0; x < 100; x++) {
      let a = 0, b = 0
      for (let i = 0; i < 200; i++) { const dx = p[i][0] - x, dy = p[i][1] - y, w = 1 / (dx * dx + dy * dy + 1e-9); a += w * p[i][2]; b += w }
      sum += a / b
    }
    return sum
  })
  return JSON.stringify({ rows, grid })
})()
