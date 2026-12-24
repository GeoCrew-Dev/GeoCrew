// The console by keyboard alone, and what a screen reader is told; the page of open-source licenses.
import { expect, look, settle, signIn, test } from './walk.mjs'

test('the map, panels and dialogs work by keyboard', async ({ page, team, words, shot }) => {
  await signIn(page, team.people.leader)
  // From the first stop of the page to the map, and the row in its middle opens with Enter.
  const map = page.locator('.map canvas').first()
  await page.locator('.skip').focus()
  await page.keyboard.press('Enter')
  await expect(map).toBeFocused()
  await expect(map).toHaveAttribute('aria-label', words('mapByKeys'))
  await look(page, { center: team.places['point:6'], zoom: 17 })
  await settle(page)
  await map.press('Enter')
  await expect(page.locator('.card').first()).toContainText('D007')
  await shot('e0-by-keys')
  await page.keyboard.press('Escape')
  await expect(page.locator('.card')).toHaveCount(0)
  await expect(map).toBeFocused()

  // Escape closes a panel and goes back to its button; in the middle of writing it does nothing.
  const chat = page.locator('.open-chat')
  await chat.focus()
  await page.keyboard.press('Enter')
  await expect(page.locator('.chat')).toBeVisible()
  await page.locator('.chat').getByRole('button', { name: new RegExp(words('lobby')) }).press('Enter')
  await page.locator('.chat textarea').fill('半句话')
  await page.keyboard.press('Escape')
  await expect(page.locator('.chat textarea')).toHaveValue('半句话')
  await page.locator('.chat').getByRole('button', { name: words('close') }).first().focus()
  await page.keyboard.press('Escape')
  await expect(page.locator('.chat')).toHaveCount(0)
  await expect(chat).toBeFocused()

  // A length measured without a mouse: Enter puts a corner in the middle of the map.
  await page.locator('.open-tools').focus()
  await page.keyboard.press('Enter')
  await page.locator('.tools').getByRole('button', { name: words('measureLength'), exact: true }).focus()
  await page.keyboard.press('Enter')
  await map.focus()
  await page.keyboard.press('Enter')
  await page.keyboard.press('ArrowRight')
  await settle(page)
  await page.keyboard.press('Enter')
  await expect(page.locator('.measured')).toContainText(/\d/)
  await shot('e1-measured-by-keys')
})

test('the licenses open in the page; the keyboard stays in them and goes back', async ({ page, team, words, shot }) => {
  await page.goto('/')
  const button = page.getByRole('button', { name: words('licenses') })
  await button.click()
  await expect(page.locator('.licenses-page details').first()).toBeVisible()
  await shot('e2-licenses-signing-in')
  await page.keyboard.press('Escape')
  await expect(button).toBeFocused()

  await signIn(page, team.people.li)
  await button.focus()
  await page.keyboard.press('Enter')
  const licenses = page.getByRole('dialog', { name: words('licenses') })
  await expect(licenses.locator('summary', { hasText: 'maplibre-gl' }).first()).toBeVisible()
  await licenses.locator('summary').first().press('Enter')
  await expect(licenses.locator('pre').first()).toContainText(/copyright|license/i)
  await shot('e3-licenses')
  // Round and round, never out into the page below.
  await page.keyboard.press('Shift+Tab')
  await page.keyboard.press('Shift+Tab')
  await page.keyboard.press('Shift+Tab')
  for (let i = 0; i < 6; i++) {
    expect(await licenses.evaluate((el) => el.contains(document.activeElement))).toBe(true)
    await page.keyboard.press('Shift+Tab')
  }
  await page.keyboard.press('Escape')
  await expect(licenses).toHaveCount(0)
  await expect(button).toBeFocused()
})

test('everything to press or fill in has a name', async ({ page, team }) => {
  await signIn(page, team.people.leader)
  const nameless = () => page.evaluate(() => [...document.querySelectorAll('button, a[href], input:not([type=hidden]), select, textarea')]
    .filter((el) => el.getClientRects().length && !(el.textContent.trim() && !/^(INPUT|SELECT|TEXTAREA)$/.test(el.tagName)) && !el.ariaLabel && !el.title && !el.labels?.length && !el.getAttribute('aria-labelledby') && !el.querySelector('img[alt]:not([alt=""])'))
    .map((el) => el.outerHTML.slice(0, 160)))
  expect(await nameless()).toEqual([])
  for (const name of ['review', 'stats', 'photos', 'calls', 'tasks', 'chat', 'tools', 'admin']) {
    // By a press, not a click: on a narrow page the panel before may lie over the button.
    await page.locator(`.open-${name}`).press('Enter')
    await page.waitForTimeout(300)
    expect(await nameless(), name).toEqual([])
    await page.locator(`.open-${name}`).press('Enter')
  }
})
