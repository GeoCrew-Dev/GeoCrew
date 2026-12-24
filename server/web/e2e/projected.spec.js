// Layers in projected coordinate systems lie where PROJ puts them.
import { expect, expectColour, look, settle, signIn, test } from './walk.mjs'

test('projected layers are drawn in place, and what cannot be drawn says why', async ({ page, team, words, shot }) => {
  await signIn(page, team.people.li)
  // The flags of tasks stand over what is looked at here.
  await page.addStyleTag({ content: '.flag { display: none }' })
  const layer = (name) => page.locator('.layers li', { hasText: name })
  await expect(layer('采样点')).toContainText(words('rows', { n: 7 }))
  // The others off, so that nothing lies over them.
  for (const name of ['地质点', '岩性分区', '地层界线']) await layer(name).getByRole('checkbox').uncheck()
  await settle(page)
  // Each sampling point's own colour is where its longitude and latitude are.
  for (let i = 0; i < 6; i++) await expectColour(page, team.places[`sample point:${i}`], '#8e24aa', `sampling point ${i}`)
  // The line's corner, and the edge of the claim halfway up its west side.
  await shot('10-projected')
  // Close enough that no label lies over them.
  await look(page, { center: [115.905, 39.995], zoom: 15 })
  await expectColour(page, [115.905, 39.995], '#00897b', 'the bend of the line')
  await look(page, { center: [115.87, 40.0], zoom: 15 })
  await expectColour(page, [115.87, 40.0], '#d81b60', 'the edge of the claim')
  await expect(layer('旧图数字化')).toContainText(words('notDrawn', { crs: 'EPSG:27700' }))
  await expect(layer('地质点')).toContainText(words('offEarth', { n: 1 }))
})
