// The photo wall: every photo by layer, person and day, and from one to its place on the map.
import { expect, makeSample, signIn, test } from './walk.mjs'

test('photos are found by layer, by who and by day, and lead to the map', async ({ page, team, words, shot }) => {
  await signIn(page, team.people.leader)
  await page.locator('.open-photos').click()
  const wall = page.locator('.wall')
  const tiles = wall.locator('.tile')
  await expect(tiles).toHaveCount(team.photos.length)
  // Their thumbnails are here, also of the one whose original is not.
  await expect(tiles.first().locator('img')).toBeVisible()
  await shot('d0-wall')

  // Li took those on every third point (sample/photos.mjs).
  const li = team.photos.filter((p) => p.point % 3 === 0).length
  await wall.getByRole('button', { name: '李工', exact: true }).click()
  await expect(tiles).toHaveCount(li)
  await expect(wall.getByRole('status')).toHaveText(words('photosSome', { n: li, total: team.photos.length }))
  await wall.getByRole('button', { name: words('ownDays') }).click()
  await wall.getByLabel(words('lastDay')).fill('2000-01-01')
  await expect(wall).toContainText(words('noPhotosHere'))
  await shot('d1-none')
  await wall.getByRole('button', { name: words('ownDays') }).click()
  await wall.getByRole('button', { name: '李工', exact: true }).click()
  await expect(wall.getByLabel(words('photoLayer'), { exact: true }).locator('option')).toHaveCount(2)

  // Large, and closed with a key; focus is back where it was.
  const enlarge = wall.locator('.tiles-of-photos .link').first()
  await enlarge.focus()
  await page.keyboard.press('Enter')
  await expect(page.locator('.large img')).toBeVisible()
  await page.keyboard.press('Escape')
  await expect(page.locator('.large')).toHaveCount(0)
  await expect(enlarge).toBeFocused()

  await tiles.first().click()
  await expect(wall).toHaveCount(0)
  await expect(page.locator('.card').first()).toBeVisible()
  await shot('d2-on-the-map')
})
