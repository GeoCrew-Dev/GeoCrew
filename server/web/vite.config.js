import { readFileSync, writeFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { defineConfig } from 'vite'
import preact from '@preact/preset-vite'

// Built into the server (ADR 0023): the output goes where Go embeds it, and its placeholder is put back so the
// folder is never missing from a checkout.
const out = fileURLToPath(new URL('../internal/webui/dist', import.meta.url))

// What the page ships of others, with their notices (ADR 0023): a LICENSE file, or for a package without one the
// license its source names, with the copyright line from that source.
const shipped = [
  { name: 'preact', file: 'node_modules/preact/LICENSE' },
  { name: 'qrcode-generator', mit: 'Copyright (c) 2009 Kazuhiko Arase' },
]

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

function notices() {
  const parts = shipped.map((p) => {
    const version = JSON.parse(readFileSync(`node_modules/${p.name}/package.json`, 'utf8')).version
    const text = p.file ? readFileSync(p.file, 'utf8') : `The MIT License\n\n${p.mit}\n\n${MIT}`
    return `${p.name} ${version}\n${'='.repeat(60)}\n\n${text.trim()}\n`
  })
  return `The GeoCrew web console includes the following software.\n\n${parts.join('\n\n')}`
}

export default defineConfig({
  plugins: [
    preact(),
    {
      name: 'keep-placeholder-and-notices',
      closeBundle() {
        writeFileSync(`${out}/.gitkeep`, '')
        writeFileSync(`${out}/licenses.txt`, notices())
      },
    },
  ],
  build: { outDir: out, emptyOutDir: true },
  // `npm run dev` against a server on this computer.
  server: {
    proxy: {
      '/api': { target: 'http://127.0.0.1:8080', ws: true },
    },
  },
})
