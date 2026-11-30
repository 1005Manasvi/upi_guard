// @ts-check
import { defineConfig, devices } from '@playwright/test';

// Runs against an already-running stack (docker compose up -d), the same build users get.
export default defineConfig({
  testDir: './tests',
  timeout: 60_000,
  expect: { timeout: 10_000 },
  retries: process.env.CI ? 1 : 0,
  reporter: process.env.CI ? [['list'], ['html', { open: 'never' }]] : 'list',
  use: {
    // 127.0.0.1, not localhost: avoids slow IPv6 fallbacks on Windows.
    baseURL: process.env.BASE_URL ?? 'http://127.0.0.1:3000',
    trace: 'retain-on-failure',
    screenshot: 'only-on-failure',
  },
  // CI uses Playwright's own Chromium (npx playwright install chromium). Locally, PW_CHANNEL=chrome (or msedge)
  // drives the browser already installed on the machine instead of downloading one.
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'], channel: process.env.PW_CHANNEL || undefined } }],
});
