// What the walks share: the sample team, signing in, pictures.
import { test as base, expect } from '@playwright/test'
import { en, zh } from '../src/i18n.js'
import { makeSample } from './sample/index.mjs'

export { expect, makeSample }

export const test = base.extend({
  // One sample team for the walks of a file that only look; one that changes things calls makeSample itself.
  team: [
    async ({}, use, info) => {
      await use(await makeSample(info.project.use.baseURL))
    },
    { scope: 'worker' },
  ],
  // The page's own words, so that a walk finds buttons by what the user reads: words('table').
  words: async ({ locale }, use) => {
    const text = locale.startsWith('zh') ? zh : en
    await use((key, args = {}) => (text[args.n === 1 ? `${key}_one` : key] ?? text[key]).replace(/\{(\w+)\}/g, (_, k) => args[k] ?? ''))
  },
  // Saves a picture of the page as it is, and checks that nothing runs off its side.
  shot: async ({ page }, use, info) => {
    await use(async (name) => {
      await settle(page)
      await page.screenshot({ path: new URL(`./shots/${info.project.name}/${name}.png`, import.meta.url).pathname })
      const over = await page.evaluate(() => document.documentElement.scrollWidth - innerWidth)
      expect(over, `${name} is wider than the page`).toBeLessThanOrEqual(0)
    })
  },
  // A page that throws fails its walk, whatever it shows.
  page: async ({ page }, use) => {
    const errors = []
    page.on('pageerror', (e) => errors.push(e.message))
    await use(page)
    expect(errors, 'errors on the page').toEqual([])
  },
})

// Waits until the map, where there is one, has drawn what it has.
export async function settle(page) {
  await page.evaluate(async () => {
    const map = document.querySelector('.map')?.map
    if (!map) return
    const still = new Promise((done) => map.once('idle', done))
    map.triggerRepaint()
    await Promise.race([still, new Promise((done) => setTimeout(done, 5000))])
  })
}

// Signs the page in as [phone], as a user does: the page shows a code, the phone lets it in.
export async function signIn(page, phone) {
  await page.goto('/')
  const code = page.locator('.code')
  await expect(code).toHaveText(/^[0-9A-Z]{4}-[0-9A-Z]{4}$/)
  await phone.approve(await code.textContent())
  await expect(page.locator('.console')).toBeVisible()
}

// What the map has drawn of a layer around the middle of the page or in [box]: the row of each feature, once.
export async function drawnRows(page, layer) {
  await settle(page)
  return page.evaluate((id) => {
    const map = document.querySelector('.map').map
    const on = map.getStyle().layers.filter((l) => l.source === `layer-${id}`).map((l) => l.id)
    return [...new Set(map.queryRenderedFeatures({ layers: on }).map((f) => f.properties.row))]
  }, layer)
}

// Where on the page the map shows a longitude and latitude.
export async function spot(page, lngLat) {
  return page.evaluate((at) => {
    const box = document.querySelector('.map')
    const p = box.map.project(at)
    const r = box.getBoundingClientRect()
    return { x: r.left + p.x, y: r.top + p.y }
  }, lngLat)
}
