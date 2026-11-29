import { writeFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { defineConfig } from 'vite'
import preact from '@preact/preset-vite'

// Built into the server (ADR 0023): the output goes where Go embeds it, and its placeholder is put back so the
// folder is never missing from a checkout.
const out = fileURLToPath(new URL('../internal/webui/dist', import.meta.url))

export default defineConfig({
  plugins: [
    preact(),
    {
      name: 'keep-placeholder',
      closeBundle() {
        writeFileSync(`${out}/.gitkeep`, '')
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
