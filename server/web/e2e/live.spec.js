// What the page says when the line to the server goes, and when a teammate's phone has said nothing for a while.
import { expect, makeSample, signIn, test } from './walk.mjs'

test('a page cut off from the server says so, until it is back', async ({ page, context, team, words, shot }) => {
  await signIn(page, team.people.leader)
  await expect(page.locator('.layers li', { hasText: '地质点' })).toContainText(words('rows', { n: 64 }))
  await context.setOffline(true)
  await expect(page.locator('.lost')).toContainText(words('lost', { at: '' }).slice(0, 8))
  await shot('07-cut-off')
  await context.setOffline(false)
  await expect(page.locator('.lost')).toHaveCount(0)
})

test('a teammate who went quiet is grey and says since when; today moves on at midnight', async ({ page, baseURL, words, shot }) => {
  await page.clock.install()
  const team = await makeSample(baseURL)
  await signIn(page, team.people.leader)
  const points = page.locator('.layers li', { hasText: '地质点' })
  await expect(points).toContainText(words('rows', { n: 64 }))
  const zhang = await team.people.zhang.online({ lon: 115.895, lat: 40.003 })
  const mate = page.locator('.teammate')
  await expect(mate).toHaveText('小张')
  await expect(mate).not.toHaveClass(/stale/)
  await page.clock.fastForward('12:10')
  await expect(mate).toHaveText(`小张 · ${words('minutesAgo', { n: 12 })}`)
  await expect(mate).toHaveClass(/stale/)
  await shot('08-quiet')

  await page.locator('summary', { hasText: words('filter') }).click()
  await page.getByRole('button', { name: words('yesterday'), exact: true }).click()
  const yesterday = await points.locator('.muted').first().textContent()
  await page.clock.fastForward('24:00:00')
  await expect(points.locator('.muted').first()).not.toHaveText(yesterday)
  zhang.close()
})
