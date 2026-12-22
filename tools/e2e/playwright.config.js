const { defineConfig } = require('@playwright/test');

module.exports = defineConfig({
  testDir: './tests',
  outputDir: 'artifacts/business-flow',
  timeout: 120000,
  expect: { timeout: 15000 },
  workers: 1,
  retries: 0,
  reporter: [['list', { printSteps: true }], ['json', { outputFile: 'artifacts/playwright-report.json' }]],
  use: {
    baseURL: process.env.E2E_BASE || 'http://127.0.0.1:8089',
    browserName: 'chromium',
    channel: process.env.E2E_CHANNEL === 'edge' ? 'msedge' : process.env.E2E_CHANNEL,
    headless: process.env.E2E_HEADLESS !== 'false',
    trace: 'retain-on-failure',
    screenshot: 'only-on-failure',
    actionTimeout: 15000,
    navigationTimeout: 20000,
  },
});
