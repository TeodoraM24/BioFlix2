import { defineConfig, devices } from '@playwright/test';
import { E2E_PORTS } from './e2e/stack';

// The tests start their own copy of the backend (project "bioflix-e2e", see e2e/stack.ts) and their own frontend
// on another port, so a dev stack / dev server you have running is never used or changed.
const gateway = `http://localhost:${E2E_PORTS.gateway}`;
const frontend = `http://localhost:${E2E_PORTS.frontend}`;

// End-to-end tests (e2e/): this frontend in a real browser against the whole backend. See e2e/README.md.
export default defineConfig({
  testDir: './e2e/tests',
  globalSetup: './e2e/global-setup.ts',
  globalTeardown: './e2e/global-teardown.ts',
  outputDir: './e2e/test-results',
  // One browser at a time: the tests share one showtime and book specific seats in it
  workers: 1,
  fullyParallel: false,
  retries: process.env.CI ? 1 : 0,
  // The booking flow is event-driven (RabbitMQ between booking, payment and ticket), so steps take a few seconds
  timeout: 120_000,
  expect: { timeout: 45_000 },
  reporter: [
    ['list'],
    ['html', { outputFolder: './e2e/playwright-report', open: process.env.CI ? 'never' : 'on-failure' }],
  ],
  use: {
    baseURL: frontend,
    trace: 'retain-on-failure',
    screenshot: 'only-on-failure',
    video: 'retain-on-failure',
    locale: 'da-DK',
    timezoneId: 'Europe/Copenhagen',
  },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'] } }],
  // Starts this frontend (Vite dev server) on its own port, with /api proxied to the test stack's gateway
  webServer: {
    command: `npm run dev -- --port ${E2E_PORTS.frontend}`,
    url: frontend,
    reuseExistingServer: false,
    timeout: 120_000,
    env: { GATEWAY_URL: gateway, VITE_AUTH_MODE: 'dev' },
  },
});
