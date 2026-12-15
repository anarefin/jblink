import { test, expect } from '@playwright/test';
import { FEATURES } from '../src/features/registry';
import { TUTORIALS } from '../src/content/tutorials';

const STATIC = ['/', '/learn', '/scenarios', '/console', '/data', '/glossary', '/settings'];
const ALL = [...STATIC, ...FEATURES.map((f) => `/${f.slug}`), ...TUTORIALS.map((t) => `/learn/${t.slug}`)];

for (const viewport of [
  { name: 'desktop', width: 1440, height: 900 },
  { name: 'mobile', width: 375, height: 800 },
]) {
  test(`every page renders without errors (${viewport.name})`, async ({ page }) => {
    await page.setViewportSize(viewport);
    const errors: string[] = [];
    page.on('pageerror', (e) => errors.push(`${page.url()}: ${e.message}`));
    page.on('console', (m) => m.type() === 'error' && errors.push(`${page.url()}: console: ${m.text()}`));
    const overflow: string[] = [];
    for (const path of ALL) {
      await page.goto(path);
      await page.waitForLoadState('networkidle');
      const wide = await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth);
      if (wide > 1) overflow.push(`${path} (+${wide}px)`);
    }
    expect(errors, errors.join('\n')).toEqual([]);
    expect(overflow, `horizontal overflow: ${overflow.join(', ')}`).toEqual([]);
  });
}

/**
 * Every endpoint form: "Fill example" then Send. Each non-destructive endpoint must answer the status
 * its example is meant to give (exampleOutcome when the example teaches an error, else successStatus),
 * and never a 5xx or a proxy refusal.
 */
test('every endpoint form sends its example', async ({ page }) => {
  test.setTimeout(15 * 60_000);
  await page.goto('/');
  await expect(page.getByText('Backend up').first()).toBeVisible({ timeout: 120_000 });
  await page.getByRole('button', { name: 'Seed demo data' }).click();
  await page.getByRole('button', { name: /Start seeding|Seed again/ }).click();
  await expect(page.getByText('Demo data ready')).toBeVisible({ timeout: 120_000 });
  await page.keyboard.press('Escape');

  const report: string[] = [];
  const bad: string[] = [];
  for (const f of FEATURES) {
    await page.goto(`/${f.slug}`);
    // Pages with a walkthrough panel (Events) open on it; the endpoint forms are under Try it.
    if (f.panel) await page.getByRole('tab', { name: 'Try it' }).click();
    for (const e of f.endpoints) {
      if (e.destructive) continue;
      await page.locator(`[data-endpoint="${e.id}"]`).click();
      const fill = page.getByRole('button', { name: 'Fill example' });
      await fill.click();
      const sendAnyway = page.getByText('Send anyway').first();
      const send = page.getByRole('button', { name: 'Send', exact: true });
      const blocked = await send.isDisabled();
      if (blocked) await sendAnyway.click();
      const resp = page.waitForResponse((r) => /\/api\/jblink(\/|\?|$)/.test(r.url()));
      await send.click();
      const r = await resp;
      const line = `${f.slug}/${e.id}: ${e.method} ${new URL(r.url()).pathname} → ${r.status()}${blocked ? ' (needed Send anyway)' : ''}`;
      report.push(line);
      const want = e.exampleOutcome?.status ?? e.successStatus;
      if (r.status() >= 500) bad.push(line + ' ' + (await r.text()).slice(0, 160));
      else if (r.status() === 403 && (await r.text()).includes('UI_PROXY')) bad.push(line + ' proxy refused');
      else if (want !== undefined && r.status() !== want) bad.push(`${line} (expected ${want}) ${(await r.text()).slice(0, 160)}`);
      else if (e.exampleOutcome) {
        expect((await r.json()).error_detail?.code, line).toBe(e.exampleOutcome.code);
        await expect(page.getByTestId('expected-outcome'), line).toBeVisible();
      }
    }
  }
  console.log(report.join('\n'));
  expect(bad, bad.join('\n')).toEqual([]);
});
