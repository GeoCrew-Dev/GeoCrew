// Tasks: the lists, one task and what was reported, giving one from the map and from a row, changing it, reporting.
import { expect, look, makeSample, settle, signIn, spot, test } from './walk.mjs'

const lists = (page, words, group) => page.locator('.tasks .talk > div', { has: page.getByRole('heading', { name: words(group) }) }).locator('li')

test('tasks are listed, flagged on the map, and show who has done what', async ({ page, team, words, shot }) => {
  await signIn(page, team.people.leader)
  await expect(page.locator('.flag')).toHaveCount(4)
  await expect(page.locator('.open-tasks .badge')).toHaveText('1')
  await page.locator('.open-tasks').click()
  await expect(lists(page, words, 'tasksMine')).toHaveCount(1)
  await expect(lists(page, words, 'tasksOthers')).toHaveCount(3)
  await expect(lists(page, words, 'tasksOver')).toHaveCount(2)
  // The one that is late comes first, and says so.
  await expect(lists(page, words, 'tasksOthers').first().locator('.warn')).toBeVisible()
  await shot('50-tasks')

  await lists(page, words, 'tasksOver').filter({ hasText: '小路' }).getByRole('button').click()
  const one = page.locator('.tasks .one')
  await expect(one).toContainText('沟口被滑坡盖住了')
  await expect(one.locator('.photo img')).toBeVisible()
  // Done, so without a flag until it is opened.
  await expect(page.locator('.flag')).toHaveCount(5)
  await shot('51-reported')
  await page.locator('.tasks').getByRole('button', { name: words('back'), exact: true }).click()

  await lists(page, words, 'tasksOthers').filter({ hasText: '断层' }).getByRole('button').click()
  await expect(one.locator('.progress li').nth(0)).toContainText(words('stepDoing'))
  await expect(one.locator('.progress li').nth(1)).toContainText(words('stepSeen'))
  await one.getByRole('button', { name: words('taskShow') }).click()
  await shot('52-one')
})

test('a flag opens its task', async ({ page, team, words }) => {
  await signIn(page, team.people.leader)
  await settle(page)
  await page.getByRole('button', { name: '带 50 个样品袋上来' }).click({ position: { x: 12, y: 8 } })
  await expect(page.locator('.tasks .one .what').first()).toHaveText('带 50 个样品袋上来')
  await expect(page.locator('.card')).toHaveCount(0)
  // Looking at one's own task says it was seen.
  await expect(page.locator('.tasks .progress')).toContainText(words('stepSeen'))
})

test('giving a task along a line, changing it, cancelling it, and doing one', async ({ page, baseURL, words, shot }) => {
  const team = await makeSample(baseURL, { name: '派活' })
  const { leader, zhao, li } = team.people
  const all = async (who) => (await who.call('GET', '/tasks')).tasks
  await signIn(page, leader)
  await page.locator('.open-tasks').click()
  await page.locator('.tasks').getByRole('button', { name: words('giveTask') }).click()
  await page.getByRole('button', { name: words('line'), exact: true }).click()
  await look(page, { center: [115.9, 40], zoom: 13 })
  const way = [[115.898, 40.004], [115.902, 40.001], [115.905, 40.003]]
  for (const at of way) {
    const p = await spot(page, at)
    await page.mouse.click(p.x, p.y)
  }
  await page.getByRole('button', { name: words('undoPoint') }).click()
  await shot('53-drawing')
  // Only while its panel is there to say so does a click give a corner.
  await page.locator('.open-chat').click()
  await expect(page.locator('.console.placing')).toHaveCount(0)
  await page.locator('.chat').getByRole('button', { name: words('close') }).click()
  await page.locator('.open-tasks').click()
  await page.getByRole('button', { name: words('next') }).click()

  const form = page.locator('.tasks form')
  await form.getByRole('button', { name: words('taskSend') }).click()
  await expect(form.getByRole('alert')).toHaveText(words('taskNoText'))
  await form.locator('textarea').fill('从这头走到那头')
  await form.getByRole('button', { name: words('taskSend') }).click()
  await expect(form.getByRole('alert')).toHaveText(words('taskNoOne'))
  await form.getByLabel(zhao.nickname).check()
  await form.locator('input[type=datetime-local]').fill('2031-05-06T17:30')
  await shot('54-what')
  await form.getByRole('button', { name: words('taskSend') }).click()
  const one = page.locator('.tasks .one')
  await expect(one).toContainText('从这头走到那头')
  let given = (await all(zhao)).find((x) => x.text === '从这头走到那头')
  expect(given.geometry.coordinates).toHaveLength(2)
  for (const i of [0, 1]) for (const k of [0, 1]) expect(Math.abs(given.geometry.coordinates[i][k] - way[i][k])).toBeLessThan(2e-4)
  expect(new Date(given.due).getTime()).toBe(await page.evaluate(() => new Date('2031-05-06T17:30').getTime()))

  // What is reported meanwhile shows by itself.
  await zhao.call('PUT', `/tasks/${given.id}/report`, { state: 'doing' })
  await expect(one.locator('.progress')).toContainText(words('stepDoing'))

  await one.getByRole('button', { name: words('editTask') }).click()
  await form.locator('textarea').fill('走到一半就行')
  // Someone else changes it first: that is said, and the next try goes through.
  await leader.call('PATCH', `/tasks/${given.id}`, { text: '走到桥头', base_version: given.version })
  await form.getByRole('button', { name: words('save') }).click()
  await expect(form.getByRole('alert')).toContainText(words('taskStale'))
  await expect(form.getByRole('alert')).toContainText('走到桥头')
  await shot('54-changed-meanwhile')
  await form.getByRole('button', { name: words('useMine') }).click()
  await expect(one).toContainText('走到一半就行')

  await one.getByRole('button', { name: words('cancelTask') }).click()
  given = (await all(leader)).find((x) => x.id === given.id)
  expect(given.cancelled_at).toBeNull()
  await one.getByRole('button', { name: words('cancelTask') }).click()
  await expect(one.getByRole('button', { name: words('restoreTask') })).toBeVisible()
  await page.locator('.tasks').getByRole('button', { name: words('back'), exact: true }).click()

  // From a row: the task points at it.
  await page.locator('.tasks').getByRole('button', { name: words('close') }).click()
  await look(page, { center: team.places['point:11'], zoom: 16 })
  const p = await spot(page, team.places['point:11'])
  await page.mouse.click(p.x, p.y)
  await page.locator('.card').getByRole('button', { name: words('giveTask') }).click()
  await expect(form).toContainText('D012')
  await form.locator('textarea').fill('再看一眼')
  await form.getByLabel(li.nickname).check()
  await form.getByRole('button', { name: words('taskSend') }).click()
  await expect(one).toContainText('再看一眼')
  expect((await all(li)).find((x) => x.text === '再看一眼').ref).toEqual({ kind: 'feature', layer: team.layers.points.id, row: team.id('point:11') })
  await page.locator('.tasks').getByRole('button', { name: words('back'), exact: true }).click()

  // The leader's own, done, with a word on it.
  await lists(page, words, 'tasksMine').getByRole('button').click()
  await one.getByRole('button', { name: words('stepDone') }).click()
  await one.locator('textarea').fill('放在桥头了')
  await one.getByRole('button', { name: words('stepDone') }).click()
  await expect(one.locator('.progress')).toContainText('放在桥头了')
  await shot('55-done')
  expect((await all(li)).find((x) => x.id === team.tasks.bags.id).assignees[0]).toMatchObject({ state: 'done', note: '放在桥头了' })
})

test('a task half written survives a look at another, and a double click ends a line', async ({ page, team, words, shot }) => {
  await signIn(page, team.people.leader)
  await page.locator('.open-tasks').click()
  await page.locator('.tasks').getByRole('button', { name: words('giveTask') }).click()
  await page.getByRole('button', { name: words('line'), exact: true }).click()
  await look(page, { center: [115.9, 40], zoom: 13 })
  const zoom = () => page.evaluate(() => document.querySelector('.map').map.getZoom())
  const before = await zoom()
  const [a, b] = [await spot(page, [115.898, 40.004]), await spot(page, [115.905, 40.003])]
  await page.mouse.click(a.x, a.y)
  // Two clicks a while apart: a double one so soon after the first would count as its third.
  await page.waitForTimeout(600)
  await page.mouse.dblclick(b.x, b.y)
  const form = page.locator('.tasks form')
  await expect(form).toContainText(words('whereLine'))
  expect(await zoom()).toBe(before)
  await form.locator('textarea').fill('写了一半')
  await page.locator('.tasks').getByRole('button', { name: words('close') }).click()
  await settle(page)
  await page.getByRole('button', { name: '带 50 个样品袋上来' }).click({ position: { x: 12, y: 8 } })
  await expect(page.locator('.tasks .one .what').first()).toHaveText('带 50 个样品袋上来')
  await shot('56-put-aside')
  await page.locator('.tasks').getByRole('button', { name: words('goOnGiving') }).click()
  await expect(form.locator('textarea')).toHaveValue('写了一半')
  await expect(form).toContainText(words('whereLine'))
})
