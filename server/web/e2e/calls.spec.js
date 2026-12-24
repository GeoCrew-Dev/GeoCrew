// Roll calls and outings: calling the roll and seeing who has not answered, reporting going out, and someone not back in time.
import { randomUUID } from 'node:crypto'
import { expect, makeSample, signIn, spot, test } from './walk.mjs'

const allOf = async (who) => (await who.call('GET', '/calls')).calls

test('the roll is called, and those who have not answered are listed', async ({ page, baseURL, words, shot }) => {
  const team = await makeSample(baseURL, { name: '点名' })
  const { leader, li, zhang, zhao, guest } = team.people
  await page.clock.install()
  await signIn(page, leader)
  await page.locator('.open-calls').click()
  const panel = page.locator('.calls')
  await expect(panel).toContainText(words('noCalls'))
  await panel.getByRole('button', { name: words('startRoll') }).click()
  await expect(panel.locator('textarea')).toHaveValue(words('rollWords'))
  await panel.getByRole('button', { name: words('ownTime') }).click()
  await panel.getByRole('button', { name: words('rollSend') }).click()
  await expect(panel.getByRole('alert')).toHaveText(words('dueNone'))
  await panel.getByRole('button', { name: words('withinMinutes', { n: 10 }) }).click()
  await panel.locator('textarea').fill('收工了，报个平安')
  await shot('62-roll')
  await panel.getByRole('button', { name: words('rollSend') }).click()
  const card = panel.locator('.call')
  await expect(card).toContainText('收工了，报个平安')
  await expect(card).toContainText(words('answeredOf', { n: 0, total: 4 }))
  const [roll] = await allOf(li)
  expect(Math.abs(Date.parse(roll.call.due) - Date.now() - 600e3)).toBeLessThan(30e3)

  await li.call('PUT', `/calls/${roll.id}/answer`, { state: 'here' })
  await zhang.call('PUT', `/calls/${roll.id}/answer`, { state: 'here', text: '还有一个点', place: { lon: 115.895, lat: 40.003 } })
  await expect(card).toContainText(words('answeredOf', { n: 2, total: 4 }))
  await expect(card).toContainText(zhao.nickname)
  await expect(card.locator('.warn')).toHaveCount(0)
  await card.locator('.progress').getByRole('button', { name: words('taskShow') }).click()
  await expect(page.locator('.pin')).toBeVisible()

  // The time is up: said on top of the page whatever is open.
  await page.clock.fastForward('11:00')
  const due = page.locator('header .due')
  await expect(due).toHaveText(words('dueMissing', { n: 2 }))
  if (!(await panel.count())) await due.click()
  await expect(card.locator('.warn', { hasText: guest.nickname })).toBeVisible()
  await shot('63-missing')
  await card.getByRole('button', { name: words('endRoll') }).click()
  await expect(due).toHaveCount(0)
  await expect(panel).toContainText(words('callsOver'))
  expect((await allOf(li))[0].call.ended_by).toBe(leader.id)
})

test('going out, and back', async ({ page, baseURL, words, shot }) => {
  const team = await makeSample(baseURL, { name: '外出' })
  const { leader, li } = team.people
  await signIn(page, li)
  await leader.call('POST', '/calls', { id: randomUUID(), kind: 'rollcall', text: '在不在', due: new Date(Date.now() + 600e3).toISOString() })
  await page.locator('header .due', { hasText: leader.nickname }).click()
  const panel = page.locator('.calls')
  await panel.getByRole('button', { name: words('iAmHere') }).click()
  await expect(page.locator('header .due')).toHaveCount(0)

  await panel.getByRole('button', { name: words('startOuting') }).click()
  await panel.getByRole('button', { name: words('outSend') }).click()
  await expect(panel.getByRole('alert')).toHaveText(words('outNowhere'))
  await panel.locator('textarea').fill('北坡，和老赵')
  await panel.getByRole('button', { name: words('outSend') }).click()
  await expect(panel.getByRole('alert')).toHaveText(words('dueNone'))
  const field = (ms) => page.evaluate((at) => new Date(at - new Date(at).getTimezoneOffset() * 60e3).toISOString().slice(0, 16), Date.now() + ms)
  // This morning instead of tomorrow's: the whole team would be told at once.
  await panel.locator('input[type=datetime-local]').fill(await field(-3600e3))
  await panel.getByRole('button', { name: words('outSend') }).click()
  await expect(panel.getByRole('alert')).toHaveText(words('duePast'))
  expect((await allOf(leader)).filter((m) => m.call.kind === 'outing')).toEqual([])
  await panel.locator('input[type=datetime-local]').fill(await field(7200e3))
  await shot('64-going-out')
  await panel.getByRole('button', { name: words('outSend') }).click()
  await expect(panel.locator('.call', { hasText: '北坡，和老赵' })).toContainText(words('myOuting'))
  await panel.getByRole('button', { name: words('iAmBack') }).click()
  await expect.poll(async () => (await allOf(leader)).find((m) => m.call.kind === 'outing').call.ended_by).toBe(li.id)
})

test('someone not back in time covers the page', async ({ page, baseURL, words, shot }) => {
  const team = await makeSample(baseURL, { name: '没回来' })
  const { leader, zhao } = team.people
  await signIn(page, leader)
  const phone = await zhao.online({ lon: 115.895, lat: 40.003 })
  const id = randomUUID()
  await zhao.call('POST', '/calls', { id, kind: 'outing', text: '后沟看断层', due: new Date(Date.now() + 1500).toISOString(), place: { lon: 115.91, lat: 39.995 } })
  const late = page.locator('.help.late')
  await expect(late).toHaveCount(0)
  // The server looks every ten seconds.
  await expect(late).toContainText(words('notBack', { name: zhao.nickname }), { timeout: 15e3 })
  await expect(late).toContainText('后沟看断层')
  await shot('65-not-back')
  await late.getByRole('button', { name: words('lastSeen') }).click()
  await expect(late).toHaveCount(0)
  await expect(page.locator('.pin')).toBeVisible()
  const map = await page.locator('.map').boundingBox()
  await expect.poll(async () => Math.abs((await spot(page, [115.895, 40.003])).x - map.x - map.width / 2)).toBeLessThan(3)
  await expect(page.locator('.sos-pin')).toHaveText('!')
  await shot('66-last-seen')

  // Put aside is not over; ending it is asked for once more.
  await page.locator('.sos').click()
  await late.getByRole('button', { name: words('theyAreBack') }).click()
  expect((await leader.call('GET', `/calls/${id}`)).call.ended_at).toBeNull()
  await late.getByRole('button', { name: words('theyAreBack') }).click()
  await expect(late).toHaveCount(0)
  await expect(page.locator('.sos')).toHaveCount(0)
  phone.close()
})
