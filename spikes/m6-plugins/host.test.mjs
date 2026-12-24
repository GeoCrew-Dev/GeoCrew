import assert from 'node:assert/strict'
import { test } from 'node:test'
import { fileURLToPath } from 'node:url'
import { effectOf, LIMITS, pretend, readPlugin, runTool } from './host.mjs'

const sample = readPlugin(fileURLToPath(new URL('sample', import.meta.url)))
const quick = { ...LIMITS, work: 200, whole: 1000 }
const plugin = (code, permissions = []) => ({ manifest: { ...sample.manifest, permissions, tools: [{ name: 't', input: { type: 'object' }, effect: 'read' }] }, code })
const run = (code, permissions, app = pretend) => runTool(plugin(code, permissions), 't', {}, app, quick)

test('the sample reads a layer page by page and says what is wrong', async () => {
  const got = await runTool(sample, 'check_attitudes', { layer: '地质点' }, pretend)
  assert.equal(got.checked, 1200)
  assert.deepEqual(got.wrong, [{ id: 'p7', why: '倾角 95' }, { id: 'p8', why: '没填倾角' }, { id: 'p1100', why: '倾向 400' }])
  await assert.rejects(runTool(sample, 'check_attitudes', { layer: '断层' }, pretend), /没有图层 断层/)
  await assert.rejects(runTool(sample, 'check_attitudes', {}, pretend), /layer/)
})

test('a plugin does not reach what it did not ask for, nor anything of the host', async () => {
  await assert.rejects(run("tools.t = () => geocrew.call('features.read', { layer: '地质点' })"), /did not ask for features.read/)
  await assert.rejects(run("tools.t = () => geocrew.call('constructor')", ['constructor']), /no such call/)
  assert.deepEqual(await run("tools.t = () => ['process', 'require', 'fetch', 'WebAssembly', '__ask', '__done', '__run'].filter((x) => x in globalThis)"), [])
})

test('one that goes on for ever is stopped, at once or later, and cannot catch it', async () => {
  for (const code of ['for (;;) {}', 'tools.t = () => { for (;;) try { for (;;) {} } catch (e) {} }', 'tools.t = async () => { for (;;) await null }', "tools.t = async () => { await geocrew.call('features.read', { layer: '地质点' }); for (;;) {} }"]) {
    await assert.rejects(run(code, ['features.read']), /stopped after 200 ms/)
  }
  await assert.rejects(run('tools.t = () => new Promise(() => {})'), /no answer within/)
})

test('one that eats the memory or the stack gets an error, and the next one runs', async () => {
  await assert.rejects(run('tools.t = () => { const a = []; for (;;) a.push(new Array(10000).fill(1)) }'), /out of memory|stopped/)
  await assert.rejects(run('tools.t = () => { const f = () => f() + 1; return f() }'), /stack/)
  assert.equal(await run('tools.t = () => 1 + 1'), 2)
})

test('a tool is taken to do no less than its plugin may', () => {
  const as = (permissions, effect) => effectOf({ permissions }, { effect })
  assert.equal(as(['features.read'], 'read'), 'read')
  assert.equal(as(['features.write'], 'read'), 'write')
  assert.equal(as(['net:example.com'], 'read'), 'destructive')
  assert.equal(as([], 'destructive'), 'destructive')
})
