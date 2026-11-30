// @ts-check
import { test, expect } from '@playwright/test';
import path from 'node:path';

const SHOTS = path.resolve(import.meta.dirname, '../../docs/screenshots');
const run = Date.now().toString(36);
const shot = (page, name) => page.screenshot({ path: path.join(SHOTS, `${name}.png`), fullPage: true });

async function register(page, name) {
  await page.goto('/login');
  await page.getByRole('button', { name: 'New here? Create an account' }).click();
  await page.getByLabel('Full name').fill(name);
  await page.getByLabel('Email').fill(`${name.toLowerCase()}.${run}@example.com`);
  await page.getByLabel('Password').fill('password123');
  await page.getByRole('button', { name: 'Create account' }).click();
  await expect(page.getByRole('heading', { name: 'Wallet' })).toBeVisible();
  return (await page.locator('.upi').textContent())?.trim() ?? '';
}

async function logout(page) {
  await page.getByRole('button', { name: 'Log out' }).click();
  await expect(page.getByRole('heading', { name: 'Log in' })).toBeVisible();
}

async function pay(page, toUpi, amount, note) {
  await page.getByLabel('To UPI ID').fill(toUpi);
  await page.getByLabel('Amount (₹)').fill(amount);
  if (note) await page.getByLabel('Note').fill(note);
  await page.getByRole('button', { name: 'Pay', exact: true }).click();
}

test('walkthrough', async ({ page }) => {
  const rahul = await register(page, 'Rahul');
  await logout(page);
  const arjun = await register(page, 'Arjun');
  await logout(page);

  // The payer: top up, pay a friend, then try to send almost everything to a day-old account.
  await register(page, 'Priya');
  await page.getByPlaceholder('Add demo money (max 50,000)').fill('20000');
  await page.getByRole('button', { name: 'Top up' }).click();
  await expect(page.locator('.balance')).toHaveText('₹20000.00');
  await pay(page, rahul, '250', 'dinner');
  await expect(page.getByText(/^Sent ₹250.00/)).toBeVisible();
  await shot(page, '01-wallet');

  await pay(page, arjun, '19000', 'urgent, as discussed on call');
  await expect(page.getByText('This payment was blocked for your safety.', { exact: false })).toBeVisible();
  await page.waitForTimeout(1500);
  await shot(page, '02-payment-blocked');
  await logout(page);

  // The reviewer.
  await page.getByLabel('Email').fill(process.env.E2E_ADMIN_EMAIL ?? '');
  await page.getByLabel('Password').fill(process.env.E2E_ADMIN_PASSWORD ?? '');
  await page.getByRole('button', { name: 'Log in' }).click();
  await expect(page.getByRole('heading', { name: 'Review queue' })).toBeVisible();
  await page.waitForTimeout(1000);
  await shot(page, '03-review-queue');

  // The blocked payment, with the SHAP reasons the payer never saw.
  await page.locator('tr', { hasText: `₹19000.00 priya` }).getByRole('link').last().click();
  await expect(page.locator('ul.shap li').first()).toBeVisible();
  await page.getByRole('button', { name: 'Generate report' }).click();
  await expect(page.getByRole('button', { name: 'Rewrite report' })).toBeVisible({ timeout: 90_000 });
  await page.waitForTimeout(1000);
  await shot(page, '04-case-shap-reasons');
  await page.getByPlaceholder('Note (optional)').fill('Confirmed with the customer: phone scam.');
  await page.getByRole('button', { name: 'Confirm fraud' }).click();
  await expect(page.getByRole('heading', { name: 'Resolution' })).toBeVisible();
  await page.waitForTimeout(1000);

  // The mule ring found by the graph scan (seeded by scripts/demo.py).
  await page.getByRole('link', { name: '← Queue' }).click();
  await page.getByRole('button', { name: 'open' }).click();
  await page.locator('tr', { hasText: 'Mule ring' }).first().getByRole('link').last().click();
  await expect(page.getByRole('heading', { name: 'Ring', exact: true })).toBeVisible();
  await page.waitForTimeout(1500);
  await shot(page, '05-mule-ring');
  await page.mouse.wheel(0, 900);
  await page.waitForTimeout(2000);
});
