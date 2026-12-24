// Statistics: by day, person, layer and value; what comes in meanwhile; the file for a spreadsheet.
import { readFile } from 'node:fs/promises'
import { expect, makeSample, signIn, test } from './walk.mjs'

test('what the team collected, counted and saved', async ({ page, team, words, shot }) => {
  const { leader, li } = team.people
  await signIn(page, leader)
  await page.locator('.open-stats').click()
  const stats = page.locator('.stats')
  const figure = (key, args) => stats.locator('figure', { has: page.getByText(words(key, args), { exact: true }) })
  await expect(stats.locator('.tiles')).toBeVisible()
  await shot('70-stats')

  // All of the points, by hand: every row there is not deleted.
  await stats.getByRole('button', { name: words('allDays') }).click()
  await stats.getByLabel(words('layerWord'), { exact: true }).selectOption({ label: '地质点' })
  const rows = (await leader.call('GET', '/changes?since=0&limit=1000')).rows.filter((r) => r.layer === team.layers.points.id && !r.deleted?.value)
  expect(rows.length).toBe(64)
  await expect(stats.locator('.tiles li').first()).toHaveText(`64 ${words('rowsWord')}`)
  // Divided by what the layer is coloured by, to begin with.
  await expect(stats.getByLabel(words('countBy'))).toHaveValue('rock')
  const granite = rows.filter((r) => r.fields.rock?.value === '花岗岩').length
  await expect(figure('perValue', { field: '岩性' }).locator('.bars li', { hasText: '花岗岩' }).locator('.value')).toHaveText(String(granite))
  const lis = rows.filter((r) => r.owner === li.id).length
  await expect(figure('perPerson').locator('.bars li', { hasText: li.nickname }).locator('.value')).toHaveText(String(lis))
  const line = figure('perPersonAndDay').locator('tr', { hasText: li.nickname })
  await expect(line.locator('td').last()).toHaveText(String(lis))
  await shot('71-by-rock')

  // A day pointed at says who did what; the same with the keyboard.
  const chart = stats.locator('.chart')
  const tip = stats.locator('.tip')
  await chart.focus()
  await page.keyboard.press('End')
  await expect(tip).toBeVisible()
  const last = await tip.textContent()
  const box = await chart.locator('svg').boundingBox()
  await page.mouse.move(box.x + box.width / 2, box.y + 60)
  await expect(tip).toBeVisible()
  expect(await tip.textContent()).not.toBe(last)
  await shot('72-a-day')

  const saving = page.waitForEvent('download')
  await stats.getByRole('button', { name: words('saveCsv') }).click()
  const saved = await saving
  expect(saved.suggestedFilename()).toMatch(/地质点.*\.csv$/)
  const text = await readFile(await saved.path(), 'utf8')
  expect(text.startsWith('\ufeff')).toBe(true)
  const lines = text.slice(1).trim().split('\r\n').map((x) => x.split(','))
  expect(lines[0]).toHaveLength(6)
  expect(lines.slice(1).reduce((n, l) => n + Number(l[4]), 0)).toBe(64)

  // The lines: how long they are, on the ellipsoid; one in a system the server does not know is said.
  await stats.getByLabel(words('layerWord'), { exact: true }).selectOption({ label: '地层界线' })
  await expect(stats.locator('.tiles')).toContainText(words('kmWord'))
  await stats.getByRole('button', { name: words('ownDays') }).click()
  await stats.getByLabel(words('firstDay')).fill('2020-01-01')
  await stats.getByLabel(words('lastDay')).fill('2020-02-01')
  await expect(stats).toContainText(words('nothingThen'))
  await stats.getByLabel(words('firstDay')).fill('2020-03-01')
  await expect(stats.getByRole('alert')).toHaveText(words('daysReversed'))
  await expect(stats).not.toContainText(words('nothingThen'))
  await stats.getByRole('button', { name: words('close') }).click()
  await expect(stats).toHaveCount(0)
})

test('what comes in while it is open is counted soon after', async ({ page, baseURL, words }) => {
  const team = await makeSample(baseURL, { name: '数一数' })
  await page.clock.install()
  await signIn(page, team.people.leader)
  await page.locator('.open-stats').click()
  await page.getByLabel(words('layerWord'), { exact: true }).selectOption({ label: '钻孔' })
  await expect(page.locator('.stats')).toContainText(words('nothingThen'))
  await team.people.zhao.push([{ layer: team.layers.empty.id, row: team.id('hole'), set: { no: 'ZK1' } }])
  await expect(page.locator('.layers li', { hasText: '钻孔' })).toContainText(words('rows', { n: 1 }))
  // Not at once, as counting is work for the server.
  await expect(page.locator('.stats')).toContainText(words('nothingThen'))
  await page.clock.fastForward('00:31')
  await expect(page.locator('.stats .tiles')).toContainText(`1 ${words('rowsWord')}`)
})
