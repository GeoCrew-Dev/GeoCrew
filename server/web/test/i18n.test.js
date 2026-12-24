import assert from 'node:assert/strict'
import { readdirSync, readFileSync } from 'node:fs'
import { test } from 'node:test'
import { en, zh } from '../src/i18n.js'

const slots = (s) => [...s.matchAll(/\{(\w+)\}/g)].map((m) => m[1]).sort()

test('every Chinese text has an English one with the same blanks, and the other way round', () => {
  const plain = Object.keys(en).filter((k) => !k.endsWith('_one'))
  assert.deepEqual(plain.sort(), Object.keys(zh).sort())
  for (const k of Object.keys(en)) {
    const base = k.replace(/_one$/, '')
    assert.deepEqual(slots(en[k]), slots(zh[base]), k)
  }
})

test('every text the pages ask for by name is there', () => {
  const src = new URL('../src/', import.meta.url)
  for (const file of readdirSync(src).filter((f) => /\.jsx?$/.test(f))) {
    for (const [, key] of readFileSync(new URL(file, src), 'utf8').matchAll(/\bt\('(\w+)'/g)) assert.ok(zh[key], `${file}: ${key}`)
  }
})
