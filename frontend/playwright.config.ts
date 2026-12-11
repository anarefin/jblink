import { defineConfig, devices } from '@playwright/test';

/**
 * Smoke tests against a running console + backend.
 *   E2E_BASE_URL (default http://localhost:3001). Start the stack first:
 *   docker compose --profile ui up -d   (or: npm run dev with the backend running)
 */
export default defineConfig({
  testDir: './e2e',
  timeout: 10 * 60_000,
  expect: { timeout: 30_000 },
  reporter: [['list']],
  use: {
    baseURL: process.env.E2E_BASE_URL ?? 'http://localhost:3001',
    trace: 'retain-on-failure',
    actionTimeout: 20_000,
  },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'] } }],
});
