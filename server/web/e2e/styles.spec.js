// Layers look as on the phone (ADR 0006): every kind of style, shape, label and symbol.
import { people } from './sample/people.mjs'
import { styled } from './sample/styled.mjs'
import { drawnRows, expect, expectColour, look, makeSample, settle, signIn, test } from './walk.mjs'

test('every style is drawn, explained in the layer list, and shows from its zoom on', async ({ page, baseURL, words, shot }) => {
  const team = await makeSample(baseURL, { name: '样式', parts: [people, styled] })
  await signIn(page, team.people.li)
  const layer = (name) => page.locator('.layers > li', { hasText: name })
  await expect(layer('化验结果')).toContainText(words('rows', { n: 5 }))
  await expect.poll(async () => (await drawnRows(page, team.layers.cross.id)).length).toBe(4)
  await shot('20-styles')

  const [x, y] = [115.9, 40]
  await look(page, { center: [x + 0.006, y + 0.022], zoom: 13.8 })
  for (let i = 0; i < 5; i++) {
    await expectColour(page, [x + 0.008, y + 0.03 - i * 0.004], '#e53935', `the big one of shape ${i}`)
    await expectColour(page, [x + 0.004, y + 0.03 - i * 0.004], '#8e24aa', `the rest of shape ${i}`)
  }
  await look(page, { center: [x + 0.025, y + 0.026], zoom: 13.8 })
  await shot('21-points')
  await expectColour(page, [x + 0.02, y + 0.028], '#d81b60', 'an assay over the bound')
  await expectColour(page, [x + 0.025, y + 0.028], '#00897b', 'one below what can be told')
  await expectColour(page, [x + 0.03, y + 0.028], '#9e9e9e', 'one that meets no rule')

  // Not before its zoom, and it says so.
  await expect(layer('节理测点')).toContainText(words('zoomIn'))
  expect(await drawnRows(page, team.layers.details.id)).toEqual([])

  const legend = (name) => layer(name).getByRole('button', { name: words('showLegend') })
  await legend('化验结果').click()
  await expect(layer('化验结果')).toContainText('达到边界品位')
  await expect(layer('化验结果')).toContainText(words('ruleBroken'))
  await expect(layer('化验结果')).toContainText(words('ruleNotHere', { what: 'date()' }))
  await expect(layer('化验结果')).toContainText(`Au ${words('contains')} <`)
  await shot('22-legend-rules')
  await legend('化验结果').click()
  await legend('富水性分区').click()
  await legend('断层').click()
  await expect(layer('富水性分区')).toContainText('10 – 100')
  await layer('富水性分区').scrollIntoViewIfNeeded()
  await shot('23-legend')

  // Closer in: the joints and their names; turned halfway round, the names of lines still read from the left.
  await look(page, { center: [x + 0.047, y + 0.006], zoom: 14.2 })
  await expect.poll(async () => (await drawnRows(page, team.layers.details.id)).length).toBe(6)
  await expect(layer('节理测点')).not.toContainText(words('zoomIn'))
  await shot('24-closer')
  await look(page, { center: [x + 0.02, y + 0.004], zoom: 13, bearing: 180 })
  await settle(page)
  await shot('25-turned')
})
