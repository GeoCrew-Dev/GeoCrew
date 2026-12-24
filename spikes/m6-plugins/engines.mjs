// Runs work.js in each engine at hand and tries what a plugin must not get away with: going on for ever, and eating the
// memory. `node engines.mjs`, and `node --jitless engines.mjs v8` for V8 without its compiler. Rhino: see README.md.
import { readFileSync } from 'node:fs'
import vm from 'node:vm'
import { newQuickJSWASMModule, newQuickJSWASMModuleFromVariant, shouldInterruptAfterDeadline } from 'quickjs-emscripten'
import ng from '@jitl/quickjs-ng-wasmfile-release-sync'

const work = readFileSync(new URL('work.js', import.meta.url), 'utf8')
const best = (runs) => runs.reduce((a, b) => (a.rows.ms + a.grid.ms <= b.rows.ms + b.grid.ms ? a : b))
const say = (name, x) => console.log(name.padEnd(22), JSON.stringify(x))

if (process.argv[2] === 'v8') {
  say('V8', best([1, 2, 3].map(() => JSON.parse(vm.runInNewContext(work, { Date })))))
} else {
  for (const [name, load] of [['QuickJS (wasm)', newQuickJSWASMModule], ['QuickJS-ng (wasm)', () => newQuickJSWASMModuleFromVariant(ng)]]) {
    const js = await load()
    const inside = (f) => {
      const rt = js.newRuntime()
      const ctx = rt.newContext()
      try { return f(rt, ctx) } finally { ctx.dispose(); rt.dispose() }
    }
    const t = performance.now()
    for (let i = 0; i < 100; i++) inside((_, ctx) => ctx.unwrapResult(ctx.evalCode('1')).dispose())
    const start = (performance.now() - t) / 100
    const error = (ctx, code) => {
      const r = ctx.evalCode(code)
      if (!r.error) return r.value.dispose(), 'went through'
      const e = ctx.dump(r.error)
      r.error.dispose()
      return `${e?.name}: ${e?.message}`
    }
    say(name, {
      ...best([1, 2, 3].map(() => inside((_, ctx) => { const h = ctx.unwrapResult(ctx.evalCode(work)); const s = ctx.getString(h); h.dispose(); return JSON.parse(s) }))),
      start_ms: +start.toFixed(2),
      endless: inside((rt, ctx) => {
        const from = performance.now()
        rt.setInterruptHandler(shouldInterruptAfterDeadline(Date.now() + 200))
        return `${error(ctx, 'try { for (;;) {} } catch (e) {} for (;;) {}')} after ${Math.round(performance.now() - from)} ms`
      }),
      memory: inside((rt, ctx) => { rt.setMemoryLimit(16 << 20); return `${error(ctx, 'const a = []; for (;;) a.push(new Array(1000).fill(1))')}; then ${error(ctx, '1 + 1')}` }),
      stack: inside((rt, ctx) => { rt.setMaxStackSize(256 << 10); return error(ctx, 'const f = () => f() + 1; f()') }),
      reaches: inside((_, ctx) => { const h = ctx.unwrapResult(ctx.evalCode("['process','require','fetch','setTimeout','WebAssembly','console'].filter((x) => x in globalThis).join()")); const s = ctx.getString(h); h.dispose(); return s || 'nothing of the host' }),
    })
  }
}
