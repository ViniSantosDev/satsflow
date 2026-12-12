import { defineConfig } from '@playwright/test'

export default defineConfig({
  testDir: './e2e',
  workers: 1,
  retries: 0,
  timeout: 90_000,
  expect: { timeout: 10_000 },
  reporter: 'list',
  use: { trace: 'off', screenshot: 'off', video: 'off' },
  webServer: {
    command: 'node server.js',
    url: 'http://localhost:8787',
    reuseExistingServer: false,
    timeout: 15_000
  }
})
