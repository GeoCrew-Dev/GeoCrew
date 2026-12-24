// Layers look as on the phone (ADR 0006): every kind of style, shape, label and symbol.
import { people } from './sample/people.mjs'
import { styled } from './sample/styled.mjs'
import { drawnRows, expect, expectColour, look, makeSample, settle, signIn, spot, test } from './walk.mjs'

// In the page: how much of a picture is near a colour.
async function share([data, [r, g, b]]) {
  const bitmap = await createImageBitmap(await (await fetch(`data:image/png;base64,${data}`)).blob())
  const pen = new OffscreenCanvas(bitmap.width, bitmap.height).getContext('2d')
  pen.drawImage(bitmap, 0, 0)
  const px = pen.getImageData(0, 0, bitmap.width, bitmap.height).data
  let n = 0
  for (let i = 0; i < px.length; i += 4) if (Math.abs(px[i] - r) + Math.abs(px[i + 1] - g) + Math.abs(px[i + 2] - b) < 150) n++
  return n / (bitmap.width * bitmap.height)
}

// In the page: how much of a picture's best row [ink] covers over the map's own colour, softened edges counted for what they are.
async function covered([data, ink]) {
  const bitmap = await createImageBitmap(await (await fetch(`data:image/png;base64,${data}`)).blob())
  const pen = new OffscreenCanvas(bitmap.width, bitmap.height).getContext('2d')
  const read = () => pen.getImageData(0, 0, bitmap.width, bitmap.height).data
  pen.fillStyle = document.querySelector('.map').map.getPaintProperty('bg', 'background-color')
  pen.fillRect(0, 0, bitmap.width, bitmap.height)
  const ground = [...read().slice(0, 3)]
  pen.drawImage(bitmap, 0, 0)
  const px = read()
  const from = (i, c) => Math.hypot(...c.map((v, k) => px[4 * i + k] - v))
  const whole = Math.hypot(...ground.map((v, k) => v - ink[k]))
  const wide = bitmap.width
  return Math.max(...Array.from({ length: bitmap.height }, (_, row) => Array.from({ length: wide }, (_, i) => Math.max(0, 1 - from(row * wide + i, ink) / whole)).reduce((x, y) => x + y) / wide))
}

// In the page: how much of a picture is not in its commonest colour, and how far the most unlike of that is from [ink].
async function patterned([data, ink]) {
  const bitmap = await createImageBitmap(await (await fetch(`data:image/png;base64,${data}`)).blob())
  const pen = new OffscreenCanvas(bitmap.width, bitmap.height).getContext('2d')
  pen.drawImage(bitmap, 0, 0)
  const px = pen.getImageData(0, 0, bitmap.width, bitmap.height).data
  const all = Array.from({ length: px.length / 4 }, (_, i) => [...px.slice(4 * i, 4 * i + 3)])
  const counts = {}
  for (const c of all) counts[c] = (counts[c] ?? 0) + 1
  const plain = Object.entries(counts).sort((a, b) => b[1] - a[1])[0][0].split(',').map(Number)
  const far = (a, b) => Math.hypot(...a.map((v, k) => v - b[k]))
  const others = all.filter((c) => far(c, plain) > 25).sort((a, b) => far(b, plain) - far(a, plain))
  return { share: others.length / all.length, off: Math.min(far(others[0] ?? plain, ink), far(plain, ink)) }
}

test('every style is drawn, explained in the layer list, and shows from its zoom on', async ({ page, baseURL, words, shot }) => {
  test.slow()
  const team = await makeSample(baseURL, { name: '样式', parts: [people, styled] })
  await signIn(page, team.people.li)
  const layer = (name) => page.locator('.layers > li', { hasText: name })
  await expect(layer('化验结果')).toContainText(words('rows', { n: 5 }))
  await expect.poll(async () => (await drawnRows(page, team.layers.cross.id)).length).toBe(4)
  await shot('20-styles')

  const [x, y] = [115.9, 40]
  await look(page, { center: [x + 0.006, y + 0.022], zoom: 13.8 })
  for (let i = 0; i < 5; i++) {
    await expectColour(page, [x + 0.008, y + 0.03 - i * 0.004], '#e53935', `the big one of shape ${i}`)
    await expectColour(page, [x + 0.004, y + 0.03 - i * 0.004], '#8e24aa', `the rest of shape ${i}`)
  }
  await look(page, { center: [x + 0.025, y + 0.026], zoom: 13.8 })
  await shot('21-points')
  await expectColour(page, [x + 0.02, y + 0.028], '#d81b60', 'an assay over the bound')
  await expectColour(page, [x + 0.025, y + 0.028], '#00897b', 'one below what can be told')
  await expectColour(page, [x + 0.03, y + 0.028], '#9e9e9e', 'one that meets no rule')

  // Not before its zoom, and it says so.
  await expect(layer('节理测点')).toContainText(words('zoomIn'))
  expect(await drawnRows(page, team.layers.details.id)).toEqual([])

  const legend = (name) => layer(name).getByRole('button', { name: words('showLegend') })
  await legend('化验结果').click()
  await expect(layer('化验结果')).toContainText('达到边界品位')
  await expect(layer('化验结果')).toContainText(words('ruleBroken'))
  await expect(layer('化验结果')).toContainText(words('ruleNotHere', { what: 'date()' }))
  await expect(layer('化验结果')).toContainText(`Au ${words('contains')} <`)
  await shot('22-legend-rules')
  await legend('化验结果').click()
  await legend('富水性分区').click()
  await legend('断层').click()
  await expect(layer('富水性分区')).toContainText('10 – 100')
  await layer('富水性分区').scrollIntoViewIfNeeded()
  await shot('23-legend')

  // The kinds of line: strokes where they begin, gaps after them; what is round a point or an area in its own colour.
  await look(page, { center: [x + 0.035, y - 0.04], zoom: 13.4 })
  await settle(page)
  await shot('26-kinds')
  await expectColour(page, [x + 0.036, y - 0.04], '#e53935', 'a hole')
  await expectColour(page, [x + 0.04, y - 0.04], '#43a047', 'a trench, square')
  await look(page, { center: [x + 0.01, y - 0.04], zoom: 13.4 })
  // How much of a line, along its middle, shows its colour: all of an unbroken one, two thirds of dashes, less than half of dots.
  const ink = async (i, colour) => {
    const [a, b] = [await spot(page, [x + 0.001, y - 0.036 - i * 0.003]), await spot(page, [x + 0.019, y - 0.036 - i * 0.003])]
    const png = await page.screenshot({ clip: { x: Math.round(a.x), y: Math.round(a.y) - 1, width: Math.round(b.x - a.x), height: 3 } })
    return page.evaluate(covered, [png.toString('base64'), colour])
  }
  expect(await ink(0, [0, 137, 123])).toBeGreaterThan(0.95)
  expect(await ink(1, [0, 137, 123])).toBeGreaterThan(0.55)
  expect(await ink(1, [0, 137, 123])).toBeLessThan(0.8)
  expect(await ink(2, [0, 137, 123])).toBeGreaterThan(0.25)
  expect(await ink(2, [0, 137, 123])).toBeLessThan(0.6)
  expect(await ink(3, [216, 27, 96])).toBeGreaterThan(0.45)
  expect(await ink(3, [216, 27, 96])).toBeLessThan(0.75)
  await expect(layer('各类工程')).toContainText(words('labelNotHere', { what: 'strftime()' }))
  await legend('富水性分区').click()
  await legend('断层').click()
  await legend('界线类型').click()
  await legend('各类工程').click()
  await layer('各类工程').scrollIntoViewIfNeeded()
  await shot('27-kinds-legend')

  // Closer in: the joints and their names; turned halfway round, the names of lines still read from the left.
  await look(page, { center: [x + 0.047, y + 0.006], zoom: 14.2 })
  await expect.poll(async () => (await drawnRows(page, team.layers.details.id)).length).toBe(6)
  await expect(layer('节理测点')).not.toContainText(words('zoomIn'))
  await shot('24-closer')
  await look(page, { center: [x + 0.02, y + 0.004], zoom: 13, bearing: 180 })
  await settle(page)
  await shot('25-turned')
})

test('rocks have their patterns and lines what stands along them, on the side it is of', async ({ page, baseURL, words, shot }) => {
  const team = await makeSample(baseURL, { name: '花纹', parts: [people, styled] })
  await signIn(page, team.people.li)
  const layer = (name) => page.locator('.layers > li', { hasText: name })
  const [x, y] = [115.9, 40]
  await expect.poll(async () => (await drawnRows(page, team.layers.units.id)).length).toBe(7)

  // How much of the page is near a colour between two places, moved [off] pixels down, one pixel high along a line.
  const seen = async (from, to, colour, off = null) => {
    const [a, b] = await page.evaluate((ends) => {
      const box = document.querySelector('.map')
      const r = box.getBoundingClientRect()
      return ends.map((at) => box.map.project(at)).map((p) => [p.x + r.left, p.y + r.top])
    }, [from, to])
    const clip = { x: Math.round(a[0]), y: Math.round(a[1]) + (off ?? 0), width: Math.round(b[0] - a[0]), height: off === null ? Math.round(b[1] - a[1]) : 1 }
    return page.evaluate(off === null ? patterned : share, [(await page.screenshot({ clip })).toString('base64'), colour])
  }

  const narrow = page.viewportSize().width < 720
  await look(page, { center: [x + 0.025, y - 0.0845], zoom: narrow ? 12.3 : 13.4 })
  await shot('28-marks')
  const [red, blue, violet, grey] = [[198, 40, 40], [21, 101, 192], [106, 27, 154], [97, 97, 97]]
  const sides = async (lon, lat, colour, off = 4) => [-off, off].reduce(async (all, d) => [...(await all), (await seen([lon + 0.001, lat], [lon + 0.019, lat], colour, d)) > 0.03], [])
  // North of it, south of it: on the right of the way each was drawn, unless its style says the left.
  expect(await sides(x, y - 0.075, red), 'drawn to the east').toEqual([false, true])
  expect(await sides(x, y - 0.078, red), 'on the left').toEqual([true, false])
  expect(await sides(x + 0.03, y - 0.075, red), 'drawn to the west').toEqual([true, false])
  expect(await sides(x, y - 0.081, blue), 'a normal fault').toEqual([false, true])
  expect(await sides(x, y - 0.09, violet, 7), 'an unconformity').toEqual([false, true])
  expect(await sides(x, y - 0.093, grey), 'none').toEqual([false, false])

  // Patterns in the edge's colour, over the colour of the area; none where the class has none, or one not known here.
  await look(page, { center: [x + 0.031, y - 0.066], zoom: narrow ? 11.9 : 13.2 })
  await shot('29-patterns')
  const inked = []
  for (const [i, colour] of [[30, 136, 229], [109, 76, 65], [0, 0, 0], [251, 140, 0], [66, 66, 66], [67, 160, 71], [142, 36, 170]].entries()) inked.push(await seen([x + i * 0.009 + 0.001, y - 0.0635], [x + i * 0.009 + 0.007, y - 0.0695], colour))
  expect(inked.map(({ share }) => share > 0.03), JSON.stringify(inked)).toEqual([true, true, true, true, true, false, false])
  expect(inked.slice(0, 5).map(({ off }) => off < 130), JSON.stringify(inked)).toEqual([true, true, true, true, true])
  for (const name of ['地层单位', '构造线']) await layer(name).getByRole('button', { name: words('showLegend') }).click()
  await layer('构造线').scrollIntoViewIfNeeded()
  await shot('2a-marks-legend')
})
