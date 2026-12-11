import { test, expect } from '@playwright/test';

/**
 * The Events page (jledger ticket 10): the cursor polling walkthrough fetches the page after the
 * cursor and moves the cursor to next_cursor, until a page comes back empty.
 */
test('events page: fetch next page advances the cursor until nothing is new', async ({ page, request }) => {
  await page.goto('/');
  await expect(page.getByText('Backend up').first()).toBeVisible({ timeout: 120_000 });

  // Make sure the log has at least one event: creating a ledger writes ledger.created.
  const created = await request.post('/api/jblink/ledgers', {
    headers: { 'x-ui-cred': 'console', 'content-type': 'application/json' },
    data: { name: `events-e2e-${Date.now()}` },
  });
  expect(created.status()).toBe(201);

  await page.goto('/events');
  await expect(page.getByText('Cursor polling, step by step')).toBeVisible();
  const cursor = page.getByTestId('event-cursor');
  await expect(cursor).toHaveText('0');
  await page.getByLabel('Page size').selectOption('100');

  await page.getByRole('button', { name: /Fetch next page/ }).click();
  const summary = page.getByTestId('event-page-summary');
  await expect(summary).toContainText(/Got \d+ events? \(seq 1 to \d+\)/);
  await expect(cursor).not.toHaveText('0');
  await expect(page.getByText('Events read so far')).toBeVisible();

  // Keep fetching until the feed is drained: the cursor then stays put.
  for (let i = 0; i < 200; i++) {
    const before = await cursor.innerText();
    await page.getByRole('button', { name: /Fetch next page/ }).click();
    await expect(summary).toContainText(new RegExp(`Nothing after seq ${before}|from ${before} to`));
    if ((await summary.innerText()).startsWith('Nothing after')) {
      await expect(cursor).toHaveText(before);
      return;
    }
  }
  throw new Error('the feed never drained');
});
