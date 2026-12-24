// The team's chat: reading it, writing in it, files, places and rows of the map, and what comes in while it is open.
import { readFile } from 'node:fs/promises'
import { outcrop } from './sample/picture.mjs'
import { expect, makeSample, settle, signIn, spot, test } from './walk.mjs'

const open = async (page, words, channel) => {
  await page.locator('.open-chat').click()
  await page.locator('.channels button', { hasText: channel }).click()
  await expect(page.locator('.message').first()).toBeVisible()
}

test('the lobby is read: names, pictures, voice, a place, a row', async ({ page, team, words, shot }) => {
  // The leader has read nothing: what others wrote counts, their own does not.
  await signIn(page, team.people.leader)
  await expect(page.locator('.open-chat .badge')).toHaveText('7')
  await expect(page).toHaveTitle(/^\(7\)/)
  await page.locator('.open-chat').click()
  await expect(page.locator('.channels li')).toHaveCount(3)
  await expect(page.locator('.channels li').first()).toContainText(words('lobby'))
  await shot('40-channels')

  await page.locator('.channels button', { hasText: words('lobby') }).click()
  const talk = page.locator('.talk')
  await expect(talk.locator('.photo img')).toBeVisible()
  await expect(talk.locator('.quote')).toContainText('D012')
  await expect(talk.locator('.bubble b')).toHaveText(`@${team.people.zhang.nickname}`)
  await expect(page.locator('.open-chat .badge')).toHaveText('2')
  // Pictures come in after the words: the newest message is still the one in sight.
  await expect(talk.locator('.message').last()).toBeInViewport()
  await shot('41-lobby')

  // The whole picture, not the small one.
  await talk.locator('.photo').click()
  await expect(page.locator('.large img')).toBeVisible()
  expect(await page.locator('.large img').evaluate((i) => i.decode().then(() => i.naturalWidth))).toBe(960)
  await shot('42-picture')
  await page.keyboard.press('Enter')
  await expect(page.locator('.large')).toHaveCount(0)

  await expect(talk.getByRole('button', { name: words('voice', { n: 3 }) })).toBeVisible()
  await talk.getByRole('button', { name: words('voice', { n: 3 }) }).click()
  await expect(talk.locator('audio')).toBeVisible()

  // The place someone sent, in the middle of the map; then the row someone sent, with its card.
  await talk.locator('.where', { hasText: '39.99' }).click()
  await expect(page.locator('.pin')).toBeVisible()
  const map = await page.locator('.map').boundingBox()
  await expect.poll(async () => Math.abs((await spot(page, [115.905, 39.99])).x - map.x - map.width / 2)).toBeLessThan(3)
  await shot('43-place')
  if ((await page.locator('.chat').count()) === 0) await page.locator('.open-chat').click()
  // On a low page the row's card reaches past the middle of the map.
  const size = page.viewportSize()
  if (size.width > 720) await page.setViewportSize({ ...size, height: 560 })
  await page.locator('.talk .where', { hasText: '地质点' }).click()
  await expect(page.locator('.card')).toContainText('D012')
  await expect(page.locator('.pin')).toHaveCount(0)
  // In sight, beside its card or above it.
  await expect.poll(async () => page.evaluate(({ x, y }) => document.elementFromPoint(x, y)?.tagName, await spot(page, team.places['point:11']))).toBe('CANVAS')
  await page.setViewportSize(size)
  await shot('44-row')
  await expect(page.locator('header .warn')).toHaveCount(0)

  // One the filter hides: the page says why the map shows nothing there, and how to see it.
  await page.locator('.card').getByRole('button', { name: words('close') }).click()
  await page.locator('summary', { hasText: words('filter') }).click()
  await page.locator('.filter').getByRole('button', { name: words('ownDays') }).click()
  await page.getByLabel(words('firstDay')).fill('2031-01-01')
  if ((await page.locator('.chat').count()) === 0) await page.locator('.open-chat').click()
  await page.locator('.talk .where', { hasText: '地质点' }).click()
  await expect(page.locator('header .warn')).toContainText(words('refFiltered'))
  await page.locator('header .warn').getByRole('button').click()
  await expect(page.locator('header .warn')).toHaveCount(0)
  await expect(page.locator('.layers li', { hasText: '地质点' })).toContainText(words('rows', { n: 64 }))
})

test('writing: text, a reply, a change, files, a place, a row', async ({ page, baseURL, words, shot }) => {
  const team = await makeSample(baseURL, { name: '说话' })
  const { li, leader, zhang } = team.people
  const latest = async (who, channel = 'lobby') => (await who.call('GET', `/channels/${channel}/messages?limit=1`)).messages[0]
  await signIn(page, li)
  await open(page, words, words('lobby'))
  const field = page.locator('.composer textarea')
  const talk = page.locator('.talk')

  await field.fill('第一行')
  await field.press('Shift+Enter')
  await field.pressSequentially('第二行 <b>不是粗体</b>')
  await field.press('Enter')
  await expect(field).toHaveValue('')
  await expect(talk.locator('.mine .text').last()).toHaveText('第一行\n第二行 <b>不是粗体</b>')
  expect((await latest(leader)).text).toBe('第一行\n第二行 <b>不是粗体</b>')

  // Someone writes meanwhile: it comes in, and answering it quotes it.
  await zhang.call('POST', '/channels/lobby/messages', { id: crypto.randomUUID(), text: `@${li.nickname} 几点收队？`, mentions: [li.id] })
  const asked = talk.locator('.message', { hasText: '几点收队' })
  await expect(asked).toContainText(words('mentionsYou'))
  await asked.getByRole('button', { name: words('moreActions') }).click()
  await asked.getByRole('button', { name: words('reply'), exact: true }).click()
  await field.fill('五点')
  await page.locator('.composer').getByRole('button', { name: '@' }).or(page.locator('.composer').getByRole('button', { name: words('mention') })).first().click()
  await page.locator('.composer .chip', { hasText: zhang.nickname }).click()
  await shot('45-replying')
  await page.locator('.send').click()
  await expect(talk.locator('.message').last().locator('.quote')).toContainText('几点收队')
  let sent = await latest(leader)
  expect(sent.mentions).toEqual([zhang.id])
  expect(sent.reply_to).toBeTruthy()

  // Changed, then answered with a thumb, then deleted, each asked for from the message.
  const mine = talk.locator('.message').last()
  await mine.getByRole('button', { name: words('moreActions') }).click()
  await mine.getByRole('button', { name: words('edit'), exact: true }).click()
  await expect(field).toHaveValue(/^五点@/)
  await page.locator('.waiting').getByRole('button').click()
  // What was half written before a message was changed is still there after.
  await expect(field).toHaveValue('')
  await field.fill('另一句写了一半')
  await mine.getByRole('button', { name: words('moreActions') }).click()
  await mine.getByRole('button', { name: words('edit'), exact: true }).click()
  await field.fill('六点')
  await field.press('Enter')
  await expect(field).toHaveValue('另一句写了一半')
  await field.fill('')
  await expect(mine).toContainText('六点')
  await expect(mine).toContainText(words('edited'))
  await mine.getByRole('button', { name: words('moreActions') }).click()
  await mine.locator('.actions').getByRole('button', { name: '👍' }).click()
  await expect(mine.locator('.reactions .on')).toHaveText('👍 1')
  await mine.getByRole('button', { name: words('moreActions') }).click()
  await mine.getByRole('button', { name: words('delete'), exact: true }).click()
  await expect(mine).toContainText(words('deleteMessage'))
  expect((await latest(leader)).deleted).toBeFalsy()
  await mine.getByRole('button', { name: words('delete'), exact: true }).click()
  await expect(mine).toContainText(words('deletedMessage'))
  expect((await latest(leader)).deleted).toBe(true)

  // Two files: the picture gets a small likeness, 640 wide.
  const plan = Buffer.from('a,b\n1,2\n')
  await page.locator('.composer input[type=file]').setInputFiles([
    { name: '露头.png', mimeType: 'image/png', buffer: outcrop(5, 960, 720) },
    { name: 'plan.csv', mimeType: 'text/csv', buffer: plan },
  ])
  await expect(page.locator('.waiting')).toHaveCount(2)
  await page.locator('.send').click()
  await expect(talk.locator('.message').last().locator('.photo img')).toBeVisible()
  sent = await latest(leader)
  expect(sent.files.map((f) => f.name)).toEqual(['露头.png', 'plan.csv'])
  expect(await talk.locator('.message').last().locator('.photo img').evaluate((i) => i.naturalWidth)).toBe(640)
  const saving = page.waitForEvent('download')
  await talk.locator('.message').last().getByRole('button', { name: words('save'), exact: true }).click()
  const saved = await saving
  expect(saved.suggestedFilename()).toBe('plan.csv')
  expect(await readFile(await saved.path())).toEqual(plan)

  // A place, by a click on the map.
  await page.locator('.composer').getByRole('button', { name: words('place') }).click()
  await expect(page.locator('.composer')).toContainText(words('clickMap'))
  await settle(page)
  await shot('46-placing')
  const box = await page.locator('.map').boundingBox()
  await page.mouse.click(box.x + 60, box.y + 60)
  await expect(page.locator('.composer .waiting')).toContainText(words('place'))
  await page.locator('.send').click()
  await expect(talk.locator('.message').last().locator('.where')).toBeVisible()
  sent = await latest(leader)
  const at = await spot(page, [sent.ref.lon, sent.ref.lat])
  expect(Math.hypot(at.x - box.x - 60, at.y - box.y - 60)).toBeLessThan(1.5)
  await shot('47-sent')
})

test('a direct message, one that cannot reach the server, and a team whose files stay', async ({ page, baseURL, words, shot }) => {
  const team = await makeSample(baseURL, { name: '私信' })
  const { li, zhao, leader } = team.people
  await signIn(page, li)
  await page.locator('.open-chat').click()
  await page.getByRole('button', { name: words('messageSomeone') }).click()
  await shot('48-whom')
  await page.locator('.channels button', { hasText: zhao.nickname }).click()
  await expect(page.locator('.chat')).toContainText(words('notPrivate'))
  await expect(page.locator('.talk')).toContainText(words('noMessages'))
  const field = page.locator('.composer textarea')

  // It never got there: what was written stays, to be sent again.
  const once = async (act) => page.route('**/messages', (route) => (route.request().method() === 'POST' ? act(route) : route.continue()), { times: 1 })
  await once((route) => route.abort())
  await field.fill('晚上对一下数据')
  await field.press('Enter')
  await expect(page.locator('.composer .warn')).toHaveText(words('notSentOffline'))
  await expect(field).toHaveValue('晚上对一下数据')
  await shot('49-not-sent')
  await field.press('Enter')
  await expect(field).toHaveValue('')
  await expect(page.locator('.message')).toHaveCount(1)
  // It got there, and only the answer was lost: it is there once, and nothing is left to send.
  await once(async (route) => {
    await route.fetch()
    await route.abort()
  })
  await field.fill('八点在三号楼')
  await field.press('Enter')
  await expect(page.locator('.message')).toHaveCount(2)
  await expect(field).toHaveValue('')
  await expect(page.locator('.composer .warn')).toHaveCount(0)

  // Only the row's owner keeps what the team keeps: its files have no way out of the page.
  const role = (await leader.call('GET', '/roles')).find((r) => r.id === 'member')
  await leader.call('PATCH', '/roles/member', { permissions: { ...role.permissions, keep_rows: 'team' }, base_version: role.version })
  await page.locator('.chat').getByRole('button', { name: words('back') }).click()
  await page.locator('.channels button', { hasText: words('lobby') }).click()
  await expect(page.locator('.kept')).toContainText(words('staysHere'))
  await expect(page.locator('.kept button')).toHaveCount(0)
})
