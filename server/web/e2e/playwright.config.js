import { mkdtempSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { defineConfig } from '@playwright/test'

// The browser walks: a real server with the sample team (sample/), and every page opened, clicked through and pictured
// in Chinese and English, light and dark, wide and as narrow as a phone. The pictures go to e2e/shots/<look>/.
const PORT = process.env.GEOCREW_E2E_PORT || 18210
const url = `http://127.0.0.1:${PORT}`
const wide = { width: 1280, height: 800 }
const narrow = { width: 390, height: 844 }
const look = (name, locale, colorScheme, viewport) => ({ name, use: { locale, colorScheme, viewport } })

export default defineConfig({
  testDir: '.',
  outputDir: './results',
  timeout: 60_000,
  expect: { timeout: 10_000 },
  workers: 2,
  fullyParallel: false,
  forbidOnly: !!process.env.CI,
  reporter: [['list']],
  use: {
    baseURL: url,
    timezoneId: 'Asia/Shanghai',
    trace: 'retain-on-failure',
    launchOptions: {
      // Without it Chromium on Linux cannot name a file in Chinese.
      env: { ...process.env, LC_ALL: 'C.UTF-8' },
      // A browser that is already here, where Playwright's own cannot be downloaded.
      executablePath: process.env.GEOCREW_BROWSER || undefined,
      // MapLibre needs WebGL, drawn by the processor where there is no graphics card.
      args: ['--no-sandbox', '--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist',
        // An address that is not the computer's own, as a phone would have to use: http://geocrew.test:<port>.
        '--host-resolver-rules=MAP geocrew.test 127.0.0.1'],
    },
  },
  projects: [
    look('zh', 'zh-CN', 'light', wide),
    look('en', 'en-US', 'light', wide),
    look('zh-dark', 'zh-CN', 'dark', wide),
    look('en-narrow', 'en-US', 'light', narrow),
    look('zh-narrow-dark', 'zh-CN', 'dark', narrow),
  ],
  webServer: {
    // The server as released, with this console in it: build the console first (npm run build).
    command: `go run ./cmd/geocrew-server -addr 127.0.0.1:${PORT} -data ${mkdtempSync(join(tmpdir(), 'geocrew-e2e-'))} -tls=off -push=false -update-check=false -join-per-minute 100000 -log-level warn`,
    cwd: '../..',
    url: `${url}/healthz`,
    timeout: 240_000,
    reuseExistingServer: false,
    gracefulShutdown: { signal: 'SIGTERM', timeout: 5000 },
  },
})
