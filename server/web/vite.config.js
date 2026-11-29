import { existsSync, readdirSync, readFileSync, writeFileSync } from 'node:fs'
import { join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { defineConfig } from 'vite'
import preact from '@preact/preset-vite'

// Built into the server (ADR 0023): the output goes where Go embeds it, and its placeholder is put back so the
// folder is never missing from a checkout.
const out = fileURLToPath(new URL('../internal/webui/dist', import.meta.url))

// Packages whose license file is not in the package: the license their source names, and its copyright line.
const noFile = {
  'qrcode-generator': 'Copyright (c) 2009 Kazuhiko Arase',
  'murmurhash-js': 'Copyright (c) 2011 Gary Court',
}

const MIT = `Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated
documentation files (the "Software"), to deal in the Software without restriction, including without limitation the
rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit
persons to whom the Software is furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all copies or substantial portions of the
Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE
WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR
COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR
OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
`

// The package a bundled module comes from: the folder right under the last node_modules of its path.
function packageOf(id) {
  const path = id.replace(/\\/g, '/').replace(/^\0/, '').split('?')[0]
  const at = path.lastIndexOf('/node_modules/')
  if (at < 0) return null
  const rest = path.slice(at + '/node_modules/'.length).split('/')
  const name = rest[0].startsWith('@') ? `${rest[0]}/${rest[1]}` : rest[0]
  return { name, dir: path.slice(0, at) + '/node_modules/' + name }
}

// The notices of every package the bundle holds (ADR 0023): its license file, or the license its source names.
function notices(packages) {
  const parts = [...packages.entries()]
    .sort(([a], [b]) => a.localeCompare(b))
    .map(([name, dir]) => {
      const pkg = JSON.parse(readFileSync(join(dir, 'package.json'), 'utf8'))
      const file = readdirSync(dir).find((f) => /^(licen[sc]e|copying)(\.(md|txt))?$/i.test(f))
      let text
      if (file) text = readFileSync(join(dir, file), 'utf8')
      else if (noFile[name] && pkg.license === 'MIT') text = `The MIT License\n\n${noFile[name]}\n\n${MIT}`
      else throw new Error(`no license text for ${name}: add it to noFile in vite.config.js`)
      return `${name} ${pkg.version} (${pkg.license})\n${'='.repeat(60)}\n\n${text.trim()}\n`
    })
  return `The GeoCrew web console includes the following software.\n\n${parts.join('\n\n')}`
}

function licenses() {
  const packages = new Map()
  return {
    name: 'licenses',
    generateBundle(_, bundle) {
      for (const chunk of Object.values(bundle)) {
        for (const id of Object.keys(chunk.modules || {})) {
          const p = packageOf(id)
          if (p && existsSync(join(p.dir, 'package.json'))) packages.set(p.name, p.dir)
        }
      }
    },
    closeBundle() {
      // A package may come built with its own dependencies inside (MapLibre GL JS does): theirs are listed too.
      const all = new Map()
      const add = (name, dir) => {
        if (all.has(name)) return
        all.set(name, dir)
        const deps = JSON.parse(readFileSync(join(dir, 'package.json'), 'utf8')).dependencies || {}
        for (const d of Object.keys(deps)) {
          const at = join('node_modules', d)
          if (existsSync(join(at, 'package.json'))) add(d, at)
        }
      }
      for (const [name, dir] of packages) add(name, dir)
      writeFileSync(`${out}/.gitkeep`, '')
      writeFileSync(`${out}/licenses.txt`, notices(all))
    },
  }
}

export default defineConfig({
  plugins: [preact(), licenses()],
  build: { outDir: out, emptyOutDir: true },
  // `npm run dev` against a server on this computer.
  server: {
    proxy: {
      '/api': { target: 'http://127.0.0.1:8080', ws: true },
    },
  },
})
