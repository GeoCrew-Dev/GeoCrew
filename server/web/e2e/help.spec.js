// Someone calls for help: the page says so over everything, takes an answer, shows where, and lets the leader end it.
import { randomUUID } from 'node:crypto'
import { expect, makeSample, signIn, spot, test } from './walk.mjs'

test('a call for help covers the page until it is dealt with', async ({ page, baseURL, words, shot }) => {
  const team = await makeSample(baseURL, { name: '求助' })
  const { leader, li, zhao } = team.people
  await signIn(page, leader)
  const help = page.locator('.help')
  await expect(help).toHaveCount(0)

  const id = randomUUID()
  const place = { lon: 115.91, lat: 39.995 }
  await li.call('POST', '/calls', { id, kind: 'help', text: '脚崴了，走不了', place })
  await expect(help).toContainText(words('needsHelp', { name: li.nickname }))
  await expect(help).toContainText('脚崴了')
  // Being shown is being seen, and the one who called is told.
  await expect.poll(async () => (await li.call('GET', `/calls/${id}`)).call.answers.map((a) => a.state)).toEqual(['seen'])
  await zhao.call('PUT', `/calls/${id}/answer`, { state: 'coming', text: '二十分钟到' })
  await expect(help).toContainText('二十分钟到')
  await shot('60-help')

  await help.getByRole('button', { name: words('iCannot') }).click()
  await expect.poll(async () => (await li.call('GET', `/calls/${id}`)).call.answers.find((a) => a.member === leader.id).state).toBe('cannot')
  await help.getByRole('button', { name: words('taskShow') }).click()
  await expect(help).toHaveCount(0)
  const map = await page.locator('.map').boundingBox()
  await expect.poll(async () => Math.abs((await spot(page, [place.lon, place.lat])).x - map.x - map.width / 2)).toBeLessThan(3)
  await shot('61-where')

  // Put aside is not over: it is still on top of the page, and opens again.
  await page.locator('.sos').click()
  await help.getByRole('button', { name: words('endHelp') }).click()
  await expect(help).toContainText(words('endHelpSure'))
  expect((await li.call('GET', `/calls/${id}`)).call.ended_at).toBeNull()
  await help.getByRole('button', { name: words('endHelp') }).click()
  await expect(help).toHaveCount(0)
  await expect(page.locator('.sos')).toHaveCount(0)
  expect((await li.call('GET', `/calls/${id}`)).call.ended_by).toBe(leader.id)
})
