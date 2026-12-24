import assert from 'node:assert/strict'
import { test } from 'node:test'
import { partsOf } from '../src/licenses.js'

test('the notices come apart by package, also where a license has rules of its own', () => {
  const line = '='.repeat(60)
  const text = `The GeoCrew web console includes the following software.\n\n@a/b 2.0.3 (MIT)\n${line}\n\nMIT\n=====\nfree\n\n\nc 1.0 (BSD-3-Clause OR MIT)\n${line}\n\nText (c) 2020\n`
  assert.deepEqual(partsOf(text), [{ title: '@a/b 2.0.3 (MIT)', text: 'MIT\n=====\nfree' }, { title: 'c 1.0 (BSD-3-Clause OR MIT)', text: 'Text (c) 2020' }])
  assert.deepEqual(partsOf(''), [])
})
