// Changing the team's data: fields, places, shapes, new rows, deleting, taking back; and two people changing the same thing.
import { expect, look, makeSample, settle, signIn, spot, test } from './walk.mjs'

const rowOf = async (who, id) => (await who.call('GET', '/changes?since=0&limit=1000')).rows.find((r) => r.id === id)
const open = async (page, team, place, zoom = 16) => {
  await look(page, { center: place, zoom })
  const p = await spot(page, place)
  await page.mouse.click(p.x, p.y)
  await expect(page.locator('.card')).toBeVisible()
}
const drag = async (page, from, to) => {
  await page.mouse.move(from.x, from.y)
  await page.mouse.down()
  await page.mouse.move((from.x + to.x) / 2, (from.y + to.y) / 2, { steps: 4 })
  await page.mouse.move(to.x, to.y, { steps: 4 })
  await page.mouse.up()
}

test('a point: its fields, its place, deleting it, each taken back', async ({ page, baseURL, words, shot }) => {
  const team = await makeSample(baseURL, { name: '改数据' })
  const { leader, li } = team.people
  const id = team.id('point:11')
  const place = team.places['point:11']
  const before = await rowOf(leader, id)
  await signIn(page, leader)
  await open(page, team, place)
  const card = page.locator('.card')
  const button = (key, args) => card.getByRole('button', { name: words(key, args), exact: true })
  const last = page.locator('.last')
  await shot('80-card')

  await button('changeFields').click()
  await card.getByLabel('倾角').fill('45D')
  await button('save').click()
  await expect(card).toContainText(words('needInteger'))
  await card.getByLabel('倾角').fill('45')
  await card.getByLabel('岩性').selectOption(before.fields.rock.value === '灰岩' ? '砂岩' : '灰岩')
  await shot('81-fields')
  // A click beside it does not throw away what was typed.
  await settle(page)
  const at = await spot(page, place)
  const beside = await page.locator('.map').boundingBox()
  await page.mouse.click(beside.x + 30, beside.y + 30)
  await expect(card.getByLabel('倾角')).toHaveValue('45')
  await settle(page)
  const still = await spot(page, place)
  expect(Math.hypot(still.x - at.x, still.y - at.y)).toBeLessThan(1)
  await button('save').click()
  await expect(last).toContainText(words('rowSaved'))
  let now = await rowOf(li, id)
  expect(now.fields.dip.value).toBe(45)
  // What was not changed keeps who wrote it and when.
  expect(now.fields.no).toEqual(before.fields.no)
  expect(now.fields.geom).toEqual(before.fields.geom)
  await last.getByRole('button', { name: words('undo') }).click()
  await expect(last).toContainText(words('undone'))
  now = await rowOf(li, id)
  expect([now.fields.dip.value, now.fields.rock.value]).toEqual([before.fields.dip.value, before.fields.rock.value])

  // Moved: by a click, then by dragging it.
  await button('movePoint').click()
  await expect(button('save')).toBeDisabled()
  await settle(page)
  const p = await spot(page, place)
  await page.mouse.click(p.x - 40, p.y - 30)
  const handle = page.locator('.handle.corner')
  await expect(handle).toHaveCount(1)
  await drag(page, { x: p.x - 40, y: p.y - 30 }, { x: p.x + 30, y: p.y - 50 })
  await shot('82-moving')
  const to = await page.evaluate(({ x, y }) => {
    const box = document.querySelector('.map')
    const r = box.getBoundingClientRect()
    return box.map.unproject([x - r.left, y - r.top]).toArray()
  }, { x: p.x + 30, y: p.y - 50 })
  await button('save').click()
  await expect(last).toContainText(words('rowSaved'))
  now = await rowOf(li, id)
  for (const k of [0, 1]) expect(Math.abs(now.fields.geom.value.coordinates[k] - to[k])).toBeLessThan(2e-5)

  await button('delete').click()
  await expect(card).toContainText(words('deleteRowSure'))
  expect((await rowOf(li, id)).deleted?.value).toBeFalsy()
  await button('delete').click()
  await expect(card).toHaveCount(0)
  await expect(last).toContainText(words('rowDeleted'))
  expect((await rowOf(li, id)).deleted.value).toBe(true)
  await last.getByRole('button', { name: words('undo') }).click()
  await expect(last).toContainText(words('undone'))
  expect((await rowOf(li, id)).deleted.value).toBe(false)
})

test('a line in metres: a corner moved, one put in, one taken out; the others stay to the last digit', async ({ page, baseURL, words, shot }) => {
  const team = await makeSample(baseURL, { name: '改线' })
  const { leader, li } = team.people
  const layer = Object.values(team.layers).find((l) => l.geometry_type === 'LineString' && l.crs !== 'EPSG:4490')
  const line = (await leader.call('GET', '/changes?since=0&limit=1000')).rows.find((r) => r.layer === layer.id)
  const was = line.fields.geom.value.coordinates
  await signIn(page, leader)
  await page.locator('.layers > li', { hasText: layer.name }).getByRole('button', { name: words('table') }).click()
  await page.locator('.table tbody tr:not(.gap)').first().dblclick()
  const card = page.locator('.card')
  const button = (key) => card.getByRole('button', { name: words(key), exact: true })
  await page.locator('.table').getByRole('button', { name: words('close') }).click()
  await settle(page)
  // Closed while the map was on its way to the line: that is in the middle all the same. Then it lies right under the card, as
  // it may after a look around.
  if (page.viewportSize().width > 720) {
    await page.evaluate(() => {
      const box = document.querySelector('.map')
      const [r, c, zoom] = [box.getBoundingClientRect(), document.querySelector('.card').getBoundingClientRect(), box.map.getZoom()]
      const middle = box.map.getCenter()
      box.map.jumpTo({ center: middle, zoom: zoom - 1.2 })
      box.map.panBy([r.width / 2 - (c.left + c.width / 2 - r.left), r.height / 2 - (c.top + 100 - r.top)], { duration: 0 })
    })
  }
  await button('changeShape').click()
  const corners = page.locator('.handle.corner')
  await expect(corners).toHaveCount(was.length)
  // Each of its corners can be taken hold of all the same.
  await expect.poll(async () => { await settle(page); return page.evaluate(() => [...document.querySelectorAll('.handle')].filter((h) => { const b = h.getBoundingClientRect(); return document.elementFromPoint(b.left + b.width / 2, b.top + b.height / 2) !== h }).length) }).toBe(0)
  await shot('83-shape')
  const at = async (l) => {
    // The handles are put anew after each change: one that has just gone is looked for again.
    // And the map below the narrow window's card gets lower as the card grows by a line, a moment after: once it stays put.
    let b = null
    await expect.poll(async () => {
      await settle(page)
      const before = b
      b = await l.boundingBox()
      return Boolean(b && before && b.x === before.x && b.y === before.y)
    }, { intervals: [150] }).toBe(true)
    return { x: b.x + b.width / 2, y: b.y + b.height / 2 }
  }
  const first = await at(corners.first())
  await drag(page, first, { x: first.x + 25, y: first.y - 20 })
  // Let go over the card, it is where it was let go at.
  const over = await card.boundingBox()
  const last = await at(corners.last())
  const to = { x: over.x + over.width / 2, y: over.y + over.height / 2 }
  await drag(page, last, to)
  await expect.poll(async () => { const b = await at(corners.last()); return Math.hypot(b.x - to.x, b.y - to.y) }).toBeLessThan(3)
  await button('undoStep').click()
  await expect.poll(async () => { const b = await at(corners.last()); return Math.hypot(b.x - last.x, b.y - last.y) }).toBeLessThan(3)
  const middle = await at(page.locator('.handle.middle').last())
  // The page is drawn anew while it is held, as it is when something comes in: it comes along all the same.
  await page.mouse.move(middle.x, middle.y)
  await page.mouse.down()
  await page.mouse.move(middle.x + 5, middle.y + 10, { steps: 3 })
  const { width, height } = page.viewportSize()
  await page.setViewportSize({ width, height: height - 1 })
  await page.evaluate(() => new Promise((done) => setTimeout(done, 300)))
  await page.mouse.move(middle.x + 10, middle.y + 25, { steps: 4 })
  await page.mouse.up()
  await page.setViewportSize({ width, height })
  await expect(corners).toHaveCount(was.length + 1)
  await expect(page.locator('.handle.on')).toHaveCount(1)
  await button('dropCorner').click()
  await expect(corners).toHaveCount(was.length)
  await button('undoStep').click()
  await expect(corners).toHaveCount(was.length + 1)
  await button('save').click()
  await expect(page.locator('.last')).toContainText(words('rowSaved'))
  const now = (await rowOf(li, line.id)).fields.geom.value.coordinates
  expect(now).toHaveLength(was.length + 1)
  expect(now[0]).not.toEqual(was[0])
  expect(now.slice(1, was.length - 1)).toEqual(was.slice(1, -1))
  expect(now.at(-1)).toEqual(was.at(-1))
})

test('a line changed by keyboard alone: corners moved, put in and taken out, saved', async ({ page, baseURL, words, shot }) => {
  const team = await makeSample(baseURL, { name: '只用键盘' })
  const { leader, li } = team.people
  const layer = Object.values(team.layers).find((l) => l.geometry_type === 'LineString' && l.crs !== 'EPSG:4490')
  const line = (await leader.call('GET', '/changes?since=0&limit=1000')).rows.find((r) => r.layer === layer.id)
  const was = line.fields.geom.value.coordinates
  await signIn(page, leader)
  await page.locator('.layers > li', { hasText: layer.name }).getByRole('button', { name: words('table') }).press('Enter')
  await page.locator('.table tbody tr:not(.gap)').first().dblclick()
  await page.locator('.table').getByRole('button', { name: words('close') }).press('Enter')
  const card = page.locator('.card')
  await card.getByRole('button', { name: words('changeShape'), exact: true }).press('Enter')
  await settle(page)
  // On the first corner at once, though the button that was pressed is gone.
  const held = () => page.evaluate(() => document.activeElement.getAttribute('aria-label'))
  const corners = page.locator('.handle.corner')
  await expect(corners).toHaveCount(was.length)
  expect(await held()).toBe(words('corner', { n: 1 }))
  for (let i = 0; i < 3; i++) await page.keyboard.press('Shift+ArrowUp')
  await expect(page.locator('.corner-at')).toContainText(/1.*\d+\.\d{6}/)
  expect(await held()).toBe(words('corner', { n: 1 }))
  // Three presses, one thing to take back.
  await card.getByRole('button', { name: words('undoStep') }).press('Enter')
  await expect(card.getByRole('button', { name: words('undoStep') })).toHaveCount(0)
  await corners.first().focus()
  await page.keyboard.press('ArrowRight')
  await page.keyboard.press('Shift+ArrowRight')
  // The next stop is halfway to the second corner: Enter makes one there, which is in hand at once.
  await page.keyboard.press('Tab')
  expect(await held()).toBe(words('newCorner'))
  await page.keyboard.press('Enter')
  await expect(corners).toHaveCount(was.length + 1)
  expect(await held()).toBe(words('corner', { n: 2 }))
  await page.keyboard.press('Shift+ArrowDown')
  await shot('83b-by-keys')
  await page.keyboard.press('Delete')
  await expect(corners).toHaveCount(was.length)
  expect(await held()).toBe(words('corner', { n: 1 }))
  // Down to two, and no further.
  for (let n = was.length; n > 2; n--) {
    await corners.last().focus()
    await page.keyboard.press('Delete')
    await expect(corners).toHaveCount(n - 1)
  }
  await page.keyboard.press('Delete')
  await expect(card.getByRole('alert')).toHaveText(words('cornersOfLine'))
  await expect(corners).toHaveCount(2)
  await shot('83c-two-left')
  await card.getByRole('button', { name: words('save'), exact: true }).press('Enter')
  await expect(page.locator('.last')).toContainText(words('rowSaved'))
  const now = (await rowOf(li, line.id)).fields.geom.value.coordinates
  expect(now).toHaveLength(2)
  expect(now[0]).not.toEqual(was[0])
  // The keyboard goes on at the row's card.
  await expect.poll(() => page.evaluate(() => !!document.activeElement.closest('.card'))).toBe(true)
})

test('an area drawn anew, one that crosses itself refused, and one row of a table', async ({ page, baseURL, words, shot }) => {
  const team = await makeSample(baseURL, { name: '新加' })
  const { leader, li } = team.people
  await signIn(page, leader)
  const add = (name) => page.locator('.layers > li', { hasText: name }).getByRole('button', { name: words('newRow') })
  const card = page.locator('.card')
  const button = (key) => card.getByRole('button', { name: words(key), exact: true })
  await add('岩性分区').click()
  await settle(page)
  const box = await page.locator('.map').boundingBox()
  // Clear of the card: on the right of a wide page, over the bottom of a narrow one.
  const [x, y] = [box.x + box.width * 0.2, box.y + box.height * 0.12]
  const click = async (dx, dy) => {
    await page.mouse.click(x + dx, y + dy)
    await page.waitForTimeout(350)
  }
  await click(0, 0)
  await click(120, 100)
  await click(120, 0)
  await click(0, 100)
  await button('next').click()
  await expect(card.getByRole('alert')).toHaveText(words('crossesItself'))
  await button('undoStep').click()
  await button('undoStep').click()
  await button('undoStep').click()
  await click(120, 0)
  await click(120, 100)
  await shot('84-new-area')
  await button('next').click()
  await card.getByLabel('代号').fill('Q4')
  await card.getByLabel('厚度').fill('12.5')
  await button('save').click()
  await expect(page.locator('.last')).toContainText(words('rowMade'))
  await expect(card).toContainText('Q4')
  await shot('85-made')
  const all = async () => (await li.call('GET', '/changes?since=0&limit=1000')).rows
  const made = (await all()).find((r) => r.fields.code?.value === 'Q4')
  expect(made.owner).toBe(leader.id)
  expect(made.fields.geom.value.type).toBe('MultiPolygon')
  expect(made.fields.geom.value.coordinates[0][0]).toHaveLength(4)
  // Taken back, it is gone for everyone.
  await page.locator('.last').getByRole('button', { name: words('undo') }).click()
  await expect(page.locator('.last')).toContainText(words('undone'))
  expect((await all()).find((r) => r.id === made.id).deleted.value).toBe(true)

  await add('样品登记').click()
  await card.getByLabel('样品号').fill('YP-99')
  await card.getByLabel('已送检').selectOption('true')
  await button('cancel').click()
  await expect(card).toContainText(words('dropChanges'))
  await button('goOn').click()
  await button('save').click()
  await expect(page.locator('.last')).toContainText(words('rowMade'))
  expect((await all()).find((r) => r.fields.no?.value === 'YP-99').fields.sent.value).toBe(true)
})

test('a delete meets a change: the card says whose each was, and who changed it may settle it', async ({ page, baseURL, words, shot }) => {
  const team = await makeSample(baseURL, { name: '删和改' })
  const { leader, li } = team.people
  const id = team.id('point:11')
  const layer = team.layers.points.id
  const { seq } = await rowOf(li, id)
  await li.push([{ layer, row: id, base_seq: seq, set: { note: '李工补的' } }])
  // The leader deletes what they last saw before that.
  await leader.push([{ layer, row: id, base_seq: seq, delete: true }])
  await signIn(page, li)
  await page.locator('header .due').click()
  const box = page.locator('.chat .theirs')
  await expect(box).toContainText(`${words('conflictDeletedBy')}${leader.nickname}`)
  await expect(box).toContainText(`${words('conflictChangedBy')}${li.nickname}`)
  await shot('87a-delete-conflict')
  await box.getByRole('button', { name: words('conflictLeave') }).click()
  await expect(page.locator('header .due')).toHaveCount(0)
  expect((await rowOf(li, id)).fields.note.value).toBe('李工补的')
})

test('two people change the same thing: the page asks which; one who may only change their own gets no buttons', async ({ page, baseURL, words, shot }) => {
  const team = await makeSample(baseURL, { name: '撞上了' })
  const { leader, li } = team.people
  const id = team.id('point:11')
  const layer = team.layers.points.id
  await signIn(page, leader)
  await open(page, team, team.places['point:11'])
  const card = page.locator('.card')
  const button = (key) => card.getByRole('button', { name: words(key), exact: true })
  await button('changeFields').click()
  await card.getByLabel('描述').fill('组长写的')
  const { seq } = await rowOf(li, id)
  await li.push([{ layer, row: id, base_seq: seq, set: { note: '李工写的', dip: 33 } }])
  await expect(page.locator('.layers > li', { hasText: '地质点' })).toContainText(words('rows', { n: 64 }))
  await button('save').click()
  await expect(card.locator('.theirs')).toContainText('李工写的')
  await expect(card.locator('.theirs')).toContainText('组长写的')
  // What only the other changed is simply theirs.
  await expect(card.locator('dl')).toContainText('33')
  await expect(page.locator('header .due')).toHaveText(words('conflictsOpen', { n: 1 }))
  await shot('86-conflict')
  await page.locator('header .due').click()
  await expect(page.locator('.chat .theirs')).toHaveCount(1)
  await shot('87-conflicts')
  await page.locator('.chat').getByRole('button', { name: words('conflictUseOther') }).click()
  await expect(page.locator('header .due')).toHaveCount(0)
  expect((await rowOf(li, id)).fields.note.value).toBe('李工写的')
  await page.locator('.chat').getByRole('button', { name: words('close') }).click()

  // Members may change only what they collected, and delete nothing.
  const { version } = (await leader.call('GET', '/roles')).find((r) => r.id === 'member')
  await leader.call('PATCH', '/roles/member', { permissions: { edit_rows: 'own', delete_rows: 'none', send_messages: true }, base_version: version })
  await page.getByRole('button', { name: words('logout') }).click()
  await signIn(page, li)
  await open(page, team, team.places['point:0'], 18)
  await expect(card).toContainText('D001')
  await expect(button('changeFields')).toBeVisible()
  await expect(button('delete')).toHaveCount(0)
  await card.getByRole('button', { name: words('close') }).click()
  await open(page, team, team.places['point:11'], 18)
  await expect(card).toContainText('D012')
  await expect(button('changeFields')).toHaveCount(0)
  await expect(button('movePoint')).toHaveCount(0)
})

test('what is being written survives a change of what one may do', async ({ page, baseURL, words, shot }) => {
  const team = await makeSample(baseURL, { name: '改权限' })
  const { leader, li } = team.people
  await signIn(page, li)
  await open(page, team, team.places['point:11'])
  const card = page.locator('.card')
  await card.getByRole('button', { name: words('changeFields') }).click()
  await card.getByLabel('倾角').fill('45')
  const base = async () => (await leader.call('GET', '/roles')).find((r) => r.id === 'member')
  let role = await base()
  const news = () => page.waitForResponse((r) => r.url().endsWith('/access'))
  let told = news()
  await leader.call('PATCH', '/roles/member', { permissions: { ...role.permissions, start_rollcall: true }, base_version: role.version })
  await told
  await expect(page.locator('.layers li', { hasText: '地质点' })).toContainText(words('rows', { n: 64 }))
  await expect(card.getByLabel('倾角')).toHaveValue('45')
  await expect(card.getByRole('button', { name: words('save') })).toBeEnabled()
  // Now they may really not: said so, and what they wrote is still there.
  role = await base()
  await leader.call('PATCH', '/roles/member', { permissions: { ...role.permissions, edit_rows: 'none' }, base_version: role.version })
  await expect(card.getByRole('alert')).toHaveText(words('barredNow'))
  await expect(card.getByRole('button', { name: words('save') })).toBeDisabled()
  await expect(card.getByLabel('倾角')).toHaveValue('45')
  await shot('8b-barred')
})
