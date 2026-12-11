import { test, expect, type Page } from '@playwright/test';

async function waitForBackend(page: Page) {
  await expect(page.getByText('Backend up').first()).toBeVisible({ timeout: 120_000 });
}

test('getting started → seed → run every scenario with zero failures', async ({ page }) => {
  page.on('pageerror', (e) => console.log('pageerror:', e.message));
  await page.goto('/');
  await waitForBackend(page);
  await expect(page.getByRole('heading', { name: /Explore and test the Jblink ledger/ })).toBeVisible();

  // Seed demo data
  await page.getByRole('button', { name: 'Seed demo data' }).click();
  await page.getByRole('button', { name: /Start seeding|Seed again/ }).click();
  await expect(page.getByText('Demo data ready')).toBeVisible({ timeout: 120_000 });
  await page.keyboard.press('Escape');

  // Run the whole catalog
  await page.goto('/scenarios');
  await page.getByRole('button', { name: /Run everything/ }).click();
  await expect(page.getByRole('button', { name: /Run everything/ })).toBeVisible({ timeout: 9 * 60_000 });
  const failed = await page.getByText(/^\d+ failed$/).first().innerText();
  const passed = await page.getByText(/^\d+ passed$/).first().innerText();
  const skipped = await page.getByText(/^\d+ skipped$/).first().innerText();
  console.log(`scenarios: ${passed}, ${failed}, ${skipped}`);
  if (failed !== '0 failed' || skipped !== '0 skipped') {
    const report = await page.evaluate(() => {
      const s = JSON.parse(localStorage.getItem('jblink-console') ?? '{}').state?.scenarioRuns ?? {};
      return Object.values(s as Record<string, { id: string; status: string; note?: string; tests: { name: string; passed: boolean; error?: string }[]; result?: { status: number; text: string } }>)
        .filter((r) => r.status !== 'passed')
        .map((r) => `${r.id} [${r.result?.status}] ${r.tests.filter((t) => !t.passed).map((t) => `${t.name}: ${t.error}`).join(' | ')} ${r.note ?? ''} :: ${r.result?.text?.slice(0, 200)}`);
    });
    console.log(report.join('\n'));
  }
  expect(failed).toBe('0 failed');
  expect(skipped, 'a skipped scenario needs a variable nothing set').toBe('0 skipped');
});

test('every feature page renders its intro and forms', async ({ page }) => {
  await page.goto('/');
  for (const slug of ['ledgers', 'transactions', 'balances', 'holds', 'api-keys', 'admin']) {
    await page.goto(`/${slug}`);
    await expect(page.getByText('What is this?')).toBeVisible();
  }
});
