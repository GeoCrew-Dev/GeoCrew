// A host without a screen, for writing and trying plugins on a computer: `node host.mjs sample check_attitudes '{"layer":"地质点"}'`.
// The plugin runs in QuickJS as it would on the phone, and reaches only what [app] serves and its manifest asked for.
import { readFileSync } from 'node:fs'
import { join } from 'node:path'
import { fileURLToPath } from 'node:url'
import Ajv from 'ajv/dist/2020.js'
import { newQuickJSWASMModule } from 'quickjs-emscripten'

const ajv = new Ajv({ strict: false, useDefaults: true })
const fits = ajv.compile(JSON.parse(readFileSync(new URL('manifest.schema.json', import.meta.url), 'utf8')))
const RANK = ['read', 'write', 'destructive']
export const LIMITS = { memory: 32 << 20, stack: 512 << 10, work: 2000, whole: 30000, answer: 4 << 20 }

export function readPlugin(dir) {
  const manifest = JSON.parse(readFileSync(join(dir, 'manifest.json'), 'utf8'))
  if (!fits(manifest)) throw new Error(`manifest.json: ${ajv.errorsText(fits.errors, { dataVar: 'manifest' })}`)
  return { manifest, code: readFileSync(join(dir, manifest.main), 'utf8') }
}

// What a tool is taken to do: no less than its plugin's permissions allow (ADR 0012).
export function effectOf(manifest, tool) {
  const floor = manifest.permissions.some((p) => p.startsWith('net:')) ? 'destructive' : manifest.permissions.includes('features.write') ? 'write' : 'read'
  return RANK[Math.max(RANK.indexOf(floor), RANK.indexOf(tool.effect))]
}

// Runs one tool once, in an engine of its own. [app] serves calls: { 'features.read': async (args) => … }.
export async function runTool({ manifest, code }, name, args, app, limits = LIMITS) {
  const tool = manifest.tools.find((t) => t.name === name)
  if (!tool) throw new Error(`no tool ${name}`)
  const input = structuredClone(args)
  const takes = ajv.compile(tool.input)
  if (!takes(input)) throw new Error(`arguments: ${ajv.errorsText(takes.errors, { dataVar: name })}`)
  // A copy of the engine for each run: one that breaks takes nothing else along.
  const rt = (await newQuickJSWASMModule()).newRuntime()
  rt.setMemoryLimit(limits.memory)
  rt.setMaxStackSize(limits.stack)
  // Only its own work counts, not how long the app takes to answer.
  let left = limits.work
  let since = null
  const spent = () => left - (since === null ? 0 : performance.now() - since) <= 0
  rt.setInterruptHandler(spent)
  const working = (f) => {
    since = performance.now()
    try { return f() } finally { left -= performance.now() - since; since = null }
  }
  const ctx = rt.newContext()
  let over = false
  let timer
  const said = (text) => new Error(spent() ? `stopped after ${limits.work} ms of work` : text)
  const fail = (h) => {
    const e = ctx.dump(h)
    h.dispose()
    return said(`${e?.name ?? 'Error'}: ${e?.message ?? e}`)
  }
  try {
    return await new Promise((resolve, reject) => {
      timer = setTimeout(() => reject(new Error(`no answer within ${limits.whole} ms`)), limits.whole)
      const jobs = () => {
        const r = working(() => rt.executePendingJobs())
        if (r.error) reject(fail(r.error))
        // Stopped in the middle of a promise, it may not get to say so itself.
        else if (spent()) reject(said())
      }
      const run = (text, file) => {
        const r = working(() => ctx.evalCode(text, file))
        if (r.error) throw fail(r.error)
        r.value.dispose()
      }
      // The only way out: text in, text back, later.
      const ask = ctx.newFunction('ask', (what, text) => {
        const [call, given] = [ctx.getString(what), JSON.parse(ctx.getString(text))]
        const p = ctx.newPromise()
        const settle = (how, value) => {
          if (over) return
          ctx.newString(value).consume((h) => p[how](h))
          p.dispose()
          jobs()
        }
        Promise.resolve()
          .then(() => {
            if (!manifest.permissions.includes(call)) throw new Error(`the plugin did not ask for ${call}`)
            if (!Object.hasOwn(app, call)) throw new Error(`no such call: ${call}`)
            return app[call](given)
          })
          .then((v) => settle('resolve', JSON.stringify(v ?? null)), (e) => settle('reject', String(e.message)))
        return p.handle
      })
      const done = ctx.newFunction('done', (ok, text) => {
        const s = ctx.getString(text)
        if (!ctx.dump(ok)) return reject(said(s))
        if (s.length > limits.answer) return reject(new Error('the answer is too big'))
        resolve(JSON.parse(s))
      })
      ctx.setProp(ctx.global, '__ask', ask)
      ctx.setProp(ctx.global, '__done', done)
      ask.dispose()
      done.dispose()
      // Kept out of the plugin's reach once wrapped.
      run(`globalThis.__run = ((ask, done) => {
        delete globalThis.__ask; delete globalThis.__done
        const { parse, stringify } = JSON
        globalThis.tools = {}
        globalThis.geocrew = Object.freeze({ call: (what, args = {}) => ask(String(what), stringify(args)).then(parse, (e) => { throw new Error(e) }) })
        return (name, args) => {
          delete globalThis.__run
          Promise.resolve().then(() => tools[name](parse(args))).then((v) => done(true, stringify(v ?? null)), (e) => done(false, String(e?.message ?? e)))
        }
      })(__ask, __done)
      Object.defineProperty(globalThis, '__run', { enumerable: false })`, 'host.js')
      const begin = ctx.getProp(ctx.global, '__run')
      try {
        run(code, manifest.main)
        const [a, b] = [ctx.newString(name), ctx.newString(JSON.stringify(input))]
        const r = working(() => ctx.callFunction(begin, ctx.undefined, a, b))
        a.dispose()
        b.dispose()
        if (r.error) throw fail(r.error)
        r.value.dispose()
      } finally {
        begin.dispose()
      }
      jobs()
    })
  } finally {
    // The engine is let go of with all that is in it, not taken apart: after running out of memory it aborts on that.
    over = true
    clearTimeout(timer)
  }
}

// A layer to try on, in place of the app.
export const pretend = {
  'features.read': async ({ layer, after, limit }) => {
    if (layer !== '地质点') throw new Error(`没有图层 ${layer}`)
    const all = Array.from({ length: 1200 }, (_, i) => ({ id: `p${i}`, values: { 倾角: i === 7 ? 95 : i === 8 ? null : i % 90, 倾向: i === 1100 ? 400 : i % 360 } }))
    const from = after ? all.findIndex((f) => f.id === after) + 1 : 0
    const features = all.slice(from, from + Math.min(limit ?? 100, 500))
    return { features, next: from + features.length < all.length ? features.at(-1).id : null }
  },
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const [dir, tool, args = '{}'] = process.argv.slice(2)
  const plugin = readPlugin(dir)
  console.log(JSON.stringify(await runTool(plugin, tool, JSON.parse(args), pretend), null, 2))
}
