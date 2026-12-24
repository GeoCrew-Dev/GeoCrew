// The tools: measuring, what lies near what, how thick points lie, files, paper; and what a member may not take away.
import { readFile } from 'node:fs/promises'
import { expect, look, makeSample, settle, signIn, spot, test } from './walk.mjs'

const open = (page) => page.locator('.open-tools').click()

test('a distance and an area are measured on the map', async ({ page, team, words, shot }) => {
  await signIn(page, team.people.leader)
  await open(page)
  const tools = page.locator('.tools')
  const button = (key) => tools.getByRole('button', { name: words(key), exact: true })
  await shot('c0-tools')
  await button('measureLength').click()
  // A thousandth of a degree each way at 40° north: 85.4 m east, 111.0 m north, by GeographicLib.
  await look(page, { center: [115.9, 40.0005], zoom: 16.5 })
  const click = async (lon, lat, how) => { const p = await spot(page, [lon, lat]); await page.mouse[how ?? 'click'](p.x, p.y) }
  await click(115.8995, 40.0002)
  await click(115.9005, 40.0002)
  await expect(tools.locator('.measured')).toContainText(/^8[4-6](\.\d)? /)
  await expect(tools).toContainText(words('east'))
  await click(115.9005, 40.0008, 'dblclick')
  await expect(tools).toContainText(words('north'))
  await expect(tools.locator('.measured')).toContainText(/^15[123](\.\d)? /)
  // Finished: another click picks a row again, or nothing.
  await click(115.8998, 40.0006)
  await expect(tools.locator('.measured')).toContainText(/^15[123](\.\d)? /)
  await shot('c1-length')

  await button('measureArea').click()
  await click(115.8995, 40.0002)
  await click(115.9005, 40.0002)
  await click(115.9005, 40.0008)
  await click(115.8995, 40.0008)
  // 85.39 m by 66.62 m, as near as a pixel of nearly a metre lets one click.
  await expect(tools.locator('.measured')).toContainText(/^5,?[5-8]\d\d /)
  await expect(tools).toContainText(words('allRound', { length: '' }).trim().slice(0, 3))
  await shot('c2-area')
  // Clicked across instead of round, the edges cross: no area then, but what to do.
  await button('measureAgain').click()
  await click(115.8995, 40.0002)
  await click(115.9005, 40.0008)
  // Two corners are no area to finish.
  await click(115.9005, 40.0002, 'dblclick')
  await expect(tools.locator('.measured')).toContainText(/^2,?[789]\d\d /)
  await button('measureOn').click()
  await click(115.8995, 40.0008)
  await expect(tools).toContainText(words('areaCrossed'))
  await expect(tools.locator('.measured')).toHaveCount(0)
  await shot('c2a-crossed')
  await button('measureAgain').click()
  for (const at of [[115.8995, 40.0002], [115.9005, 40.0002], [115.9005, 40.0008], [115.8995, 40.0008]]) await click(...at)
  await button('undoPoint').click()
  await expect(tools.locator('.measured')).toContainText(/^2,?[789]\d\d /)
})

test('what lies near is found, shown and chosen; points as a heat map', async ({ page, team, words, shot }) => {
  await signIn(page, team.people.leader)
  await open(page)
  const tools = page.locator('.tools')
  const button = (key) => tools.getByRole('button', { name: words(key), exact: true })
  await button('reach').click()
  await button('nearLook').click()
  await expect(tools.getByRole('alert')).toHaveText(words('nearNoFrom'))
  await tools.getByLabel(words('nearFrom')).selectOption(team.layers.samples.id)
  await tools.getByLabel(words('nearMetres')).fill('一百')
  await button('nearLook').click()
  await expect(tools.getByRole('alert')).toHaveText(words('nearWrong', { n: 50 }))
  await tools.getByLabel(words('nearMetres')).fill('300')
  await button('nearLook').click()
  await expect(tools.getByRole('status')).toContainText(words('nearFound', { n: 300 }))
  await expect(page.locator('.reach')).toBeVisible()
  await settle(page)
  // The sheet is painted round a sample, and not half a kilometre away.
  const inked = (lon, lat) => page.evaluate(([x, y]) => {
    const map = document.querySelector('.map').map
    const p = map.project([x, y])
    const sheet = document.querySelector('.reach')
    const k = sheet.width / sheet.clientWidth
    return sheet.getContext('2d').getImageData(Math.round(p.x * k), Math.round(p.y * k), 1, 1).data[3]
  }, [lon, lat])
  const at = Object.entries(team.places).find(([k]) => k.startsWith('sample:'))?.[1]
  if (at) expect(await inked(at[0], at[1])).toBeGreaterThan(200)
  await shot('c3-near')
  await tools.getByRole('button', { name: words('nearShow') }).first().click()
  await expect(page.locator('.table tr[aria-selected=true]').first()).toBeVisible()
  await shot('c4-near-chosen')
  await page.locator('.table').getByRole('button', { name: words('close'), exact: true }).click()

  // On a narrow page the panel made room for the table.
  if ((await tools.count()) === 0) await open(page)
  await button('heat').click()
  await tools.getByLabel(words('heatLayer')).selectOption(team.layers.points.id)
  await expect.poll(() => page.evaluate(() => !!document.querySelector('.map').map.getLayer('heat'))).toBe(true)
  // The slip at 0°, 0° does not make every point reach across the country.
  await expect(tools).toContainText(words('heatReach', { length: words('metres', { n: 500 }) }))
  await page.evaluate(() => document.querySelector('.map').map.jumpTo({ center: [115.9, 40], zoom: 12.5 }))
  await shot('c5-heat')
  await tools.getByLabel(words('heatBy')).selectOption({ label: '倾角' })
  await expect(tools.locator('.heat-key')).toBeVisible()
  await button('heat').click()
  await expect.poll(() => page.evaluate(() => !!document.querySelector('.map').map.getLayer('heat'))).toBe(false)
})

test('a table goes into files: all of it, what it shows, what is chosen; only what one may take', async ({ page, baseURL, words, shot }) => {
  const team = await makeSample(baseURL, { name: '导出' })
  const { leader, li } = team.people
  await signIn(page, li)
  const row = page.locator('.layers > li', { hasText: '地质点' })
  await row.getByRole('button', { name: words('table') }).click()
  const table = page.locator('.table')
  const save = async (key) => {
    const saving = page.waitForEvent('download')
    await table.getByRole('button', { name: words(key), exact: true }).click()
    const file = await saving
    return { name: file.suggestedFilename(), text: await readFile(await file.path(), 'utf8') }
  }
  await table.getByRole('button', { name: words('saveFile') }).click()
  await expect(table.locator('.saving')).toContainText(words('willSave', { n: 64 }))
  await shot('c6-save')
  const csv = await save('saveAsCsv')
  expect(csv.name).toBe('地质点.csv')
  expect(csv.text.startsWith('\ufeff点号')).toBe(true)
  const json = await save('saveAsGeoJson')
  const { features } = JSON.parse(json.text)
  expect(features).toHaveLength(64)
  const one = features.find((f) => f.id === team.id('point:11'))
  one.geometry.coordinates.slice(0, 2).forEach((v, i) => expect(v).toBeCloseTo(team.places['point:11'][i], 9))
  // What the table shows, and of that what is chosen.
  await table.getByRole('searchbox').fill('D01')
  await table.locator('tbody tr:not(.gap)').first().click()
  await table.getByLabel(words('onlyChosen', { n: 1 })).check()
  expect(JSON.parse((await save('saveAsGeoJson')).text).features.map((f) => f.properties['点号'])).toEqual(['D010'])

  // The team keeps only what each collected: so does a file.
  const role = (await leader.call('GET', '/roles')).find((r) => r.id === 'member')
  await leader.call('PATCH', '/roles/member', { permissions: { ...role.permissions, keep_rows: 'team' }, base_version: role.version })
  await table.getByLabel(words('onlyChosen', { n: 1 })).uncheck()
  await table.getByRole('searchbox').fill('')
  await expect(table.locator('.saving .warn')).toBeVisible()
  const mine = JSON.parse((await save('saveAsGeoJson')).text).features
  expect(mine.length).toBeGreaterThan(0)
  expect(new Set(mine.map((f) => f.properties[words('collectedBy')]))).toEqual(new Set([li.nickname]))
  await shot('c7-own')
  const now = (await leader.call('GET', '/roles')).find((r) => r.id === 'member')
  await leader.call('PATCH', '/roles/member', { permissions: { ...now.permissions, export_data: false }, base_version: now.version })
  await expect(table.locator('.saving')).toContainText(words('takeNone'))
  await table.getByRole('button', { name: words('close'), exact: true }).last().click()
  // Nor does it go on paper.
  await open(page)
  await page.locator('.tools').getByRole('button', { name: words('print') }).click()
  await expect(page.locator('.print')).toContainText(words('printNotAllowed'))
  await expect(page.locator('.print-ask').getByRole('button', { name: words('print'), exact: true })).toBeDisabled()
})

test('a sheet to print: its size, its scale, its legend', async ({ page, team, words, shot }) => {
  await signIn(page, team.people.leader)
  await settle(page)
  await open(page)
  await page.locator('.tools').getByRole('button', { name: words('print') }).click()
  const print = page.locator('.print')
  const go = print.locator('.print-ask').getByRole('button', { name: words('print'), exact: true })
  await expect(go).toBeEnabled()
  await expect(print.locator('.legend-box')).toContainText('地质点')
  await shot('c8-print')
  await print.getByLabel(words('scale')).selectOption('10000')
  await expect(go).toBeEnabled()
  // A hundred metres on the ground are a centimetre on paper, 37.8 of its pixels: measured on the printed map's own middle.
  const px = await page.evaluate(() => {
    const map = document.querySelector('.sheet-map > div').map
    const c = map.getCenter()
    // 100 m east at the ellipsoid's radius there.
    const s = Math.sin((c.lat * Math.PI) / 180)
    const deg = 100 / ((6378137 * Math.cos((c.lat * Math.PI) / 180)) / Math.sqrt(1 - 0.00669438 * s * s) / (180 / Math.PI))
    return map.project([c.lng + deg, c.lat]).x - map.project(c).x
  })
  expect(px).toBeGreaterThan(37.6)
  expect(px).toBeLessThan(38)
  await print.getByRole('button', { name: 'A3' }).click()
  await print.getByRole('button', { name: words('standing') }).click()
  await print.getByLabel(words('sheetTitle')).fill('西山实际材料图')
  await expect(go).toBeEnabled()
  await shot('c9-print-a3')
  const pdf = await page.pdf({ preferCSSPageSize: true, printBackground: true })
  const size = /\/MediaBox\s*\[\s*0 0 ([\d.]+) ([\d.]+)\s*\]/.exec(pdf.toString('latin1'))
  // Points: 297 by 420 mm.
  expect(Math.abs(Number(size[1]) - 841.9)).toBeLessThan(2)
  expect(Math.abs(Number(size[2]) - 1190.6)).toBeLessThan(2)
  expect(pdf.toString('latin1').match(/\/Type\s*\/Page\b/g)).toHaveLength(1)
  if (process.env.GEOCREW_PDF) await (await import('node:fs/promises')).writeFile(process.env.GEOCREW_PDF, pdf)
  await page.keyboard.press('Escape')
  await expect(print).toHaveCount(0)
})
