// @ts-check
import { defineConfig, devices } from '@playwright/test';

// Not a test suite: walks through the app to produce the README screenshots and a walkthrough video.
//   npx playwright test --config capture/capture.config.js
// Expects a stack seeded with scripts/demo.py (so the queue has a ring case) and E2E_ADMIN_EMAIL / _PASSWORD.
export default defineConfig({
  testDir: '.',
  timeout: 180_000,
  outputDir: './out',
  reporter: 'list',
  use: {
    baseURL: process.env.BASE_URL ?? 'http://127.0.0.1:3000',
    viewport: { width: 1280, height: 800 },
    video: { mode: 'on', size: { width: 1280, height: 800 } },
    // Slow enough for a viewer to follow each step.
    launchOptions: { slowMo: 350 },
  },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'], viewport: { width: 1280, height: 800 },
                                          channel: process.env.PW_CHANNEL || undefined } }],
});
