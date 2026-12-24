// The photo wall: every photo by layer, person and day, and from one to its place on the map.
import { expect, makeSample, signIn, test } from './walk.mjs'

const all = (team) => team.photos.length + 2

test('photos are found by layer, by who and by day, and lead to the map', async ({ page, team, words, shot }) => {
  await signIn(page, team.people.leader)
  await page.locator('.open-photos').click()
  const wall = page.locator('.wall')
  const tiles = wall.locator('.tile')
  await expect(tiles).toHaveCount(all(team))
  // Their thumbnails are here, also of the one whose original is not.
  await expect(tiles.locator('img').first()).toBeVisible()
  await shot('d0-wall')

  // Li took those on every third point, and the film (sample/photos.mjs).
  const li = team.photos.filter((p) => p.point % 3 === 0).length + 1
  await wall.getByRole('button', { name: '李工', exact: true }).click()
  await expect(tiles).toHaveCount(li)
  await expect(wall.getByRole('status')).toHaveText(words('photosSome', { n: li, total: all(team) }))
  await wall.getByRole('button', { name: words('ownDays') }).click()
  await wall.getByLabel(words('lastDay')).fill('2000-01-01')
  await expect(wall).toContainText(words('noPhotosHere'))
  await shot('d1-none')
  await wall.getByRole('button', { name: words('ownDays') }).click()
  await wall.getByRole('button', { name: '李工', exact: true }).click()
  await expect(wall.getByLabel(words('photoLayer'), { exact: true }).locator('option')).toHaveCount(2)

  // Films and recordings by themselves: each says what it is, and plays over the page.
  const kinds = wall.getByRole('group', { name: words('photoKind') })
  await kinds.getByRole('button', { name: words('recording') }).click()
  await expect(tiles).toHaveCount(1)
  await wall.getByRole('button', { name: new RegExp(`^${words('play')}`) }).click()
  // This browser may have no way to play what phones record: then it says so.
  await expect(page.locator('.large audio, .large [role=alert]')).toHaveCount(1)
  await page.keyboard.press('Escape')
  await kinds.getByRole('button', { name: words('video') }).click()
  await expect(tiles).toHaveCount(1)
  await expect(tiles.locator('img')).toBeVisible()
  await expect(tiles.locator('.is')).toContainText(`${words('video')} · 14 KB`)
  await shot('d3-video')
  await wall.getByRole('button', { name: new RegExp(`^${words('play')}`) }).click()
  await expect(page.locator('.large video, .large [role=alert]')).toHaveCount(1)
  await shot('d4-playing')
  await page.locator('.large').getByRole('button', { name: words('close') }).click()
  await expect(page.locator('.large')).toHaveCount(0)
  await kinds.getByRole('button', { name: words('photo'), exact: true }).click()
  await expect(tiles).toHaveCount(team.photos.length)

  // Large, and closed with a key; focus is back where it was.
  const enlarge = wall.locator('.tiles-of-photos .link').first()
  await enlarge.focus()
  await page.keyboard.press('Enter')
  await expect(page.locator('.large img')).toBeVisible()
  await page.keyboard.press('Escape')
  await expect(page.locator('.large')).toHaveCount(0)
  await expect(enlarge).toBeFocused()

  await wall.getByRole('button', { name: words('allKinds') }).click()
  await tiles.first().click()
  await expect(wall).toHaveCount(0)
  await expect(page.locator('.card').first()).toBeVisible()
  await shot('d2-on-the-map')
})
