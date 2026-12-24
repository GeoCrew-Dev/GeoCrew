// Reviewing what was collected: the leader says which layers, someone goes through them one by one, returns with a reason
// or passes; whoever collected it sees why, and what they change comes back.
import { expect, makeSample, settle, signIn, spot, test } from './walk.mjs'

const reviewsOf = async (who) => Object.fromEntries((await who.call('GET', '/reviews')).reviews.map((r) => [r.row, r]))

test('the leader opens a layer for review and goes through it by hand and by keys', async ({ page, baseURL, words, shot }) => {
  const team = await makeSample(baseURL, { name: '审核' })
  const { leader, li, zhang } = team.people
  await signIn(page, leader)
  const open = page.locator('.open-review')
  const panel = page.locator('.review')
  await open.click()
  await expect(panel).toContainText(words('reviewLayersHint'))
  await shot('90-layers')
  await panel.getByLabel('地质点').check()
  await panel.getByRole('button', { name: words('done') }).click()
  // The oldest first: D001, with its photo, on the map as well.
  await expect(panel.locator('dl')).toContainText('D001')
  await expect(panel).toContainText(words('nthOf', { i: 1, n: 64 }))
  await expect(open.locator('.badge')).toHaveText('64')
  await expect(panel.locator('.photos img')).toHaveCount(1)
  await settle(page)
  const at = await spot(page, team.places['point:0'])
  const map = await page.locator('.map').boundingBox()
  const top = await panel.boundingBox()
  expect(at.x > map.x && at.x < map.x + map.width && at.y > map.y && at.y < map.y + map.height, 'the row is on the map').toBe(true)
  if (page.viewportSize().width <= 720) expect(at.y, 'the row is above the panel').toBeLessThan(top.y)
  await shot('91-one')

  // Returning needs a reason.
  await panel.getByRole('button', { name: words('return'), exact: true }).click()
  await panel.locator('form').getByRole('button', { name: words('return'), exact: true }).click()
  await expect(panel.getByRole('alert')).toHaveText(words('returnNeedsNote'))
  // P, R, J and K are letters while one writes.
  await panel.locator('textarea').pressSequentially('prjk 缺产状，补量一个')
  await shot('92-why')
  await panel.locator('textarea').press('Control+Enter')
  await expect(panel.locator('dl')).toContainText('D002')
  let all = await reviewsOf(li)
  expect(all[team.id('point:0')]).toMatchObject({ state: 'returned', verdict: { note: 'prjk 缺产状，补量一个', by: leader.id } })

  await page.keyboard.press('p')
  await expect(panel.locator('dl')).toContainText('D003')
  await page.keyboard.press('j')
  await expect(panel.locator('dl')).toContainText('D004')
  await page.keyboard.press('k')
  await expect(panel.locator('dl')).toContainText('D003')
  all = await reviewsOf(li)
  expect(all[team.id('point:1')].state).toBe('passed')
  // Passed one too many: taken back, it is here again.
  await panel.getByRole('button', { name: words('takeBack') }).click()
  await expect(panel.locator('dl')).toContainText('D002')
  expect((await reviewsOf(li))[team.id('point:1')].state).toBe('pending')

  // Someone changes what is being looked at: it is not passed as it was.
  const pushed = await zhang.push([{ layer: team.layers.points.id, row: team.id('point:1'), base_seq: 1e9, set: { note: '补了一句' } }])
  expect(pushed).toHaveLength(1)
  await expect(panel.locator('dl')).toContainText('补了一句')
  await page.keyboard.press('p')
  await expect(panel.getByRole('alert')).toHaveText(words('reviewChanged'))
  await expect(panel.locator('dl')).toContainText('D002')
  await page.keyboard.press('p')
  await expect(panel.locator('dl')).toContainText('D003')

  // Changed since it was returned: to be reviewed again, with the reason of last time.
  await li.push([{ layer: team.layers.points.id, row: team.id('point:0'), base_seq: 1e9, set: { dip: 33 } }])
  await expect(panel.locator('.chip.on')).toContainText('63')
  await page.keyboard.press('k')
  await expect(panel.locator('dl')).toContainText('D001')
  await expect(panel.locator('.said')).toContainText('prjk 缺产状，补量一个')
  await shot('93-again')
  await panel.getByRole('button', { name: new RegExp(`^${words('passed')}`) }).click()
  await expect(panel.locator('dl')).toContainText('D002')
  await shot('94-passed')
})

test('whoever collected it sees what came back and why, and cannot review', async ({ page, baseURL, words, shot }) => {
  const team = await makeSample(baseURL, { name: '退回' })
  const { leader, li } = team.people
  const layer = team.layers.points.id
  await leader.call('PUT', `/reviews/layers/${layer}`, { on: true })
  const { seq } = await leader.call('GET', '/changes?since=0&limit=1000')
  await leader.call('POST', '/reviews', { state: 'returned', note: '照片糊了，重拍', base_seq: seq, rows: [{ layer, row: team.id('point:3') }] })
  await signIn(page, li)
  const open = page.locator('.open-review')
  await expect(open.locator('.badge')).toHaveText('1')
  await open.click()
  const panel = page.locator('.review')
  await expect(panel.locator('dl')).toContainText('D004')
  await expect(panel.locator('.said')).toContainText('照片糊了，重拍')
  await expect(panel).toContainText(words('reviewLookOnly'))
  await expect(panel.getByRole('button', { name: words('pass'), exact: true })).toHaveCount(0)
  await page.keyboard.press('p')
  await shot('95-mine')
  expect((await reviewsOf(leader))[team.id('point:3')].state).toBe('returned')
  // The leader ends the review: the list goes, wherever it is open.
  await leader.call('PUT', `/reviews/layers/${layer}`, { on: false })
  await expect(open).toHaveCount(0)
})

test('the keys mark nothing that is not looked at: not under a call for help, nor with a reason half written', async ({ page, baseURL, words, shot }) => {
  const team = await makeSample(baseURL, { name: '按错' })
  const { leader, li } = team.people
  const layer = team.layers.points.id
  await leader.call('PUT', `/reviews/layers/${layer}`, { on: true })
  await signIn(page, leader)
  await page.locator('.open-review').click()
  const panel = page.locator('.review')
  await expect(panel.locator('dl')).toContainText('D001')
  await page.keyboard.press('p')
  await expect(panel.locator('dl')).toContainText('D002')
  await li.call('POST', '/calls', { id: team.id('sos'), kind: 'help', text: '', at: new Date().toISOString(), client_now: new Date().toISOString() })
  const help = page.locator('.help')
  await expect(help).toBeVisible()
  await page.keyboard.press('p')
  await page.keyboard.press('p')
  await help.getByRole('button', { name: words('close'), exact: true }).click()
  await expect(panel.locator('dl')).toContainText('D002')

  await page.keyboard.press('r')
  await panel.locator('textarea').fill('照片糊了')
  await page.locator('.map canvas').first().focus()
  await page.keyboard.press('p')
  await expect(panel.locator('textarea')).toHaveValue('照片糊了')
  await shot('96-half')
  expect(Object.values(await reviewsOf(leader)).filter((r) => r.state !== 'pending')).toHaveLength(1)
})
