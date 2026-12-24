// The attribute table: searching, sorting, filtering, choosing rows; and the filter by person and time, on the map too.
import { many, MANY } from './sample/many.mjs'
import { people } from './sample/people.mjs'
import { drawnRows, expect, makeSample, settle, signIn, test } from './walk.mjs'

const cells = (page, n) => page.locator(`.table tbody tr:not(.gap) td:nth-child(${n})`).allTextContents()

test('a table is sorted, searched and filtered, and the map can follow it', async ({ page, team, words, shot }) => {
  await signIn(page, team.people.leader)
  const points = page.locator('.layers > li', { hasText: '地质点' })
  await points.getByRole('button', { name: words('table') }).click()
  const table = page.locator('.table')
  const count = table.locator('.count')
  const head = (name) => table.getByRole('columnheader', { name })

  // Rock, then the steepest first within each.
  await head('岩性').locator('.sort').click()
  await head('倾角').locator('.sort').click({ modifiers: ['Shift'] })
  await head('倾角').locator('.sort').click({ modifiers: ['Shift'] })
  await expect(head('倾角')).toHaveAttribute('aria-sort', 'descending')
  const [rocks, dips] = [await cells(page, 2), (await cells(page, 4)).map(Number)]
  expect(new Set(rocks).size).toBeGreaterThan(1)
  for (let i = 1; i < rocks.length; i++) {
    if (rocks[i] === rocks[i - 1]) expect(dips[i]).toBeLessThanOrEqual(dips[i - 1])
    else expect(rocks.lastIndexOf(rocks[i - 1]), 'each rock in one run').toBe(i - 1)
  }
  await shot('30-sorted')

  await table.getByRole('searchbox').fill('d00 花岗')
  const found = (await cells(page, 1)).length
  expect(found).toBeGreaterThan(0)
  await expect(count).toHaveText(words('rowsOf', { n: found, total: 64 }))
  await table.getByRole('searchbox').fill('哪儿也没有')
  await expect(table).toContainText(words('nothingFound'))
  await shot('31-nothing')
  await table.getByRole('button', { name: words('clear') }).click()
  await expect(count).toHaveText(words('rows', { n: 64 }))

  // Steep limestone, on the map as well.
  await head('岩性').locator('.ask').click()
  await page.locator('.ask-box').getByRole('checkbox', { name: '灰岩' }).check()
  await shot('32-choose-values')
  await page.keyboard.press('Escape')
  await head('倾角').locator('.ask').click()
  await page.locator('.ask-box').getByRole('spinbutton', { name: words('atLeast') }).fill('40')
  await page.locator('.ask-box').getByRole('button', { name: words('done') }).click()
  await expect(count).not.toHaveText(words('rows', { n: 64 }))
  const steep = await cells(page, 4)
  expect(steep.every((d) => Number(d) >= 40)).toBe(true)
  expect((await drawnRows(page, team.layers.points.id)).length).toBeGreaterThan(steep.length)
  await table.getByRole('checkbox', { name: words('onlyTheseOnMap') }).check()
  await page.evaluate(() => document.querySelector('.map').map.jumpTo({ center: [115.9, 40], zoom: 11 }))
  await expect.poll(async () => (await drawnRows(page, team.layers.points.id)).length).toBe(steep.length)
  await shot('33-only-these')

  // By the keyboard: down twice, Enter opens the row.
  await table.locator('.scroll').focus()
  await page.keyboard.press('Home')
  await page.keyboard.press('ArrowDown')
  await expect(table.locator('tr.picked')).toHaveCount(1)
  const second = (await cells(page, 1))[1]
  await expect(table.locator('tr.picked td').first()).toHaveText(second)
  await page.keyboard.press('Enter')
  await expect(page.locator('.card')).toContainText(second)
  await page.locator('.card').getByRole('button', { name: words('close') }).click()
  // Several, from one to another.
  await table.locator('tbody tr:not(.gap)').nth(0).click()
  await table.locator('tbody tr:not(.gap)').nth(2).click({ modifiers: ['Shift'] })
  await expect(table).toContainText(words('chosen', { n: 3 }))
  await settle(page)
  await shot('34-chosen')
  // Closed, it narrows the map no longer.
  await table.locator('.close').click()
  await page.evaluate(() => document.querySelector('.map').map.jumpTo({ center: [115.9, 40], zoom: 11 }))
  await expect.poll(async () => (await drawnRows(page, team.layers.points.id)).length).toBeGreaterThan(50)
})

test('who and when hold for the map and the tables', async ({ page, team, words, shot }) => {
  await signIn(page, team.people.leader)
  const points = page.locator('.layers > li', { hasText: '地质点' })
  await expect(points).toContainText(words('rows', { n: 64 }))
  await page.getByText(words('filter'), { exact: true }).click()
  await page.getByRole('button', { name: '小张' }).click()
  await expect(points).toContainText(words('rowsOf', { n: 20, total: 64 }))
  await expect.poll(async () => (await drawnRows(page, team.layers.points.id)).length).toBe(20)
  await points.getByRole('button', { name: words('table') }).click()
  await expect(page.locator('.table .count')).toHaveText(words('rowsOf', { n: 20, total: 64 }))
  expect(new Set(await cells(page, 7))).toEqual(new Set(['小张']))
  await page.getByRole('button', { name: words('yesterday') }).click()
  await shot('35-person-and-day')
  const days = new Set((await cells(page, 8)).map((c) => c.slice(0, 10)))
  expect(days.size).toBeLessThanOrEqual(1)
  await page.getByRole('button', { name: words('showEveryone') }).click()
  await expect(page.locator('.table .count')).toHaveText(words('rows', { n: 64 }))
  // Unticked, a layer leaves both.
  await points.getByRole('checkbox').uncheck()
  await expect(page.locator('.table')).toHaveCount(0)
})

test('a hundred thousand rows scroll', async ({ page, baseURL, words, shot }, info) => {
  test.skip(info.project.name !== 'zh', 'once is enough')
  test.setTimeout(240_000)
  const team = await makeSample(baseURL, { name: '很多', parts: [people, many] })
  await signIn(page, team.people.li)
  const layer = page.locator('.layers > li', { hasText: '十万个点' })
  await expect(layer).toContainText(words('rows', { n: MANY }), { timeout: 120_000 })
  await layer.getByRole('button', { name: words('table') }).click()
  const scroll = page.locator('.table .scroll')
  await expect(page.locator('.table tbody tr').first()).toBeVisible()
  expect(await page.locator('.table tbody tr').count()).toBeLessThan(80)
  await scroll.evaluate((el) => (el.scrollTop = el.scrollHeight))
  // The first drawing of so many points keeps a browser without a graphics card busy for a while.
  await expect(page.locator('.table')).toContainText(`P${MANY - 1}`, { timeout: 60_000 })
  // How long the page itself takes, from the click or the last letter to the table showing it.
  const took = (act) =>
    page.evaluate(async (what) => {
      const start = performance.now()
      const before = document.querySelector('.table tbody').textContent + document.querySelector('.table .count').textContent
      if (what === 'sort') document.querySelectorAll('.table .sort')[1].click()
      else {
        const box = document.querySelector('.table input[type=search]')
        box.value = what
        box.dispatchEvent(new Event('input', { bubbles: true }))
      }
      while (document.querySelector('.table tbody').textContent + document.querySelector('.table .count').textContent === before) await new Promise((r) => setTimeout(r, 1))
      return performance.now() - start
    }, act)
  await scroll.evaluate((el) => (el.scrollTop = 0))
  const sorting = await took('sort')
  await expect(page.locator('.table tbody tr:not(.gap) td:nth-child(2)').first()).toHaveText('0')
  const searching = await took('P9999')
  await expect(page.locator('.table .count')).toHaveText(words('rowsOf', { n: 11, total: MANY }))
  console.log(`sorted in ${Math.round(sorting)} ms, searched in ${Math.round(searching)} ms`)
  expect(Math.max(sorting, searching)).toBeLessThan(5000)
  await shot('36-many')
})
