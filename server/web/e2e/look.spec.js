// Signing in and looking around, from the page a user first opens.
import { drawnRows, expect, makeSample, signIn, spot, test } from './walk.mjs'

test('signing in with a code, looking around and signing out', async ({ page, team, words, shot }) => {
  await page.goto('/')
  await expect(page.locator('.code')).toHaveText(/^[0-9A-Z]{4}-[0-9A-Z]{4}$/)
  await expect(page.locator('.qr svg')).toBeVisible()
  await shot('01-login')
  await signIn(page, team.people.leader)
  await expect(page.locator('.layers > li')).toHaveCount(9)
  await expect(page.locator('.members li')).toHaveCount(5)
  await expect(page.getByText(team.name)).toBeVisible()
  // The point left at 0°, 0° does not decide where the map looks: the survey does.
  await expect.poll(async () => (await drawnRows(page, team.layers.points.id)).length).toBeGreaterThan(50)
  await shot('02-map')

  // The table of the points, and a row of it on the map.
  const points = page.locator('.layers li', { hasText: '地质点' })
  await expect(points).toContainText(words('rows', { n: 64 }))
  await points.getByRole('button', { name: words('table') }).click()
  await expect(page.locator('.table tbody tr')).toHaveCount(64)
  await expect(page.locator('.table')).toContainText('<b>不是网页</b>')
  await shot('03-table')
  await page.locator('.table tbody tr', { hasText: 'D007' }).click()
  // It comes to the middle of the map, however small the map is.
  await expect
    .poll(async () => {
      const box = await page.locator('.map').boundingBox()
      const p = await spot(page, team.places['point:6'])
      return Math.hypot(p.x - (box.x + box.width / 2), p.y - (box.y + box.height / 2))
    })
    .toBeLessThan(3)
  await shot('04-row-on-map')
  await page.locator('.table').getByRole('button', { name: words('close') }).click()

  // A point clicked on the map says what it is.
  const p = await spot(page, team.places['point:6'])
  await page.mouse.click(p.x, p.y)
  await expect(page.locator('.card')).toBeVisible()
  await shot('05-card')
  await page.locator('.card').getByRole('button', { name: words('close') }).click()

  await page.getByRole('button', { name: words('logout') }).click()
  await expect(page.locator('.code')).toBeVisible()
})

test('what others do shows without a reload', async ({ page, baseURL, words, shot }) => {
  const team = await makeSample(baseURL)
  await signIn(page, team.people.leader)
  const points = page.locator('.layers li', { hasText: '地质点' })
  await expect(points).toContainText(words('rows', { n: 64 }))
  const zhang = await team.people.zhang.online({ lon: 115.895, lat: 40.003 })
  await expect(page.locator('.teammate')).toContainText('小张')
  await expect(page.locator('.members li', { hasText: '小张' }).locator('.online')).toBeVisible()
  await team.people.zhang.push([{ layer: team.layers.points.id, row: team.id('new'), set: { geom: { type: 'Point', coordinates: [115.9, 40.001] }, no: 'D070' } }])
  await expect(points).toContainText(words('rows', { n: 65 }))
  await expect.poll(() => drawnRows(page, team.layers.points.id)).toContain(team.id('new'))
  await shot('06-live')
  zhang.stopSharing()
  await expect(page.locator('.teammate')).toHaveCount(0)
  zhang.close()
})
