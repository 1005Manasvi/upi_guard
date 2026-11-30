// @ts-check
import { test, expect } from '@playwright/test';

// The whole story through a real browser and the real stack (nginx -> backend -> fraud model -> PostgreSQL):
// a normal payment goes through, a scam-like one is blocked, and an admin reviews and confirms it.

const ADMIN_EMAIL = process.env.E2E_ADMIN_EMAIL;
const ADMIN_PASSWORD = process.env.E2E_ADMIN_PASSWORD;
const run = Date.now().toString(36);

test.describe.configure({ mode: 'serial' });

/** Registers through the UI and returns the new account's UPI ID as shown on the wallet card. */
async function register(page, name) {
  await page.goto('/login');
  await page.getByRole('button', { name: 'New here? Create an account' }).click();
  await page.getByLabel('Full name').fill(name);
  await page.getByLabel('Email').fill(`${name.toLowerCase()}.${run}@e2e.test`);
  await page.getByLabel('Password').fill('password123');
  await page.getByRole('button', { name: 'Create account' }).click();
  await expect(page.getByRole('heading', { name: 'Wallet' })).toBeVisible();
  const upi = (await page.locator('.upi').textContent())?.trim();
  expect(upi).toMatch(/@upiguard$/);
  return upi;
}

async function logout(page) {
  await page.getByRole('button', { name: 'Log out' }).click();
  await expect(page.getByRole('heading', { name: 'Log in' })).toBeVisible();
}

async function pay(page, toUpi, amount) {
  await page.getByLabel('To UPI ID').fill(toUpi);
  await page.getByLabel('Amount (₹)').fill(amount);
  await page.getByRole('button', { name: 'Pay', exact: true }).click();
}

let payerUpi;

test('a normal payment goes through and a scam-like one is blocked', async ({ page }) => {
  const friendUpi = await register(page, 'Friend');
  await logout(page);
  const newbieUpi = await register(page, 'Newbie');
  await logout(page);

  payerUpi = await register(page, 'Payer');
  await page.getByPlaceholder('Add demo money (max 50,000)').fill('20000');
  await page.getByRole('button', { name: 'Top up' }).click();
  await expect(page.locator('.balance')).toHaveText('₹20000.00');

  // Everyday payment to a friend.
  await pay(page, friendUpi, '250');
  await expect(page.getByText(`Sent ₹250.00 to ${friendUpi}.`)).toBeVisible();
  await expect(page.locator('.balance')).toHaveText('₹19750.00');

  // Almost everything to an account created a minute ago: the fraud model blocks it.
  await pay(page, newbieUpi, '19000');
  await expect(page.getByText('This payment was blocked for your safety. No money left your wallet.')).toBeVisible();
  // The payer is told nothing about why (no reasons, no score).
  await expect(page.getByText(/score|SHAP|reason/i)).toHaveCount(0);
  await expect(page.locator('.balance')).toHaveText('₹19750.00');
  await expect(page.locator('tr', { hasText: newbieUpi }).getByText('BLOCKED')).toBeVisible();
});

test('an admin sees why it was blocked and confirms fraud', async ({ page }) => {
  test.skip(!ADMIN_EMAIL || !ADMIN_PASSWORD, 'Set E2E_ADMIN_EMAIL and E2E_ADMIN_PASSWORD to run the admin part');
  expect(payerUpi, 'the first test must have run').toBeTruthy();

  await page.goto('/login');
  await page.getByLabel('Email').fill(ADMIN_EMAIL);
  await page.getByLabel('Password').fill(ADMIN_PASSWORD);
  await page.getByRole('button', { name: 'Log in' }).click();
  await expect(page.getByRole('heading', { name: 'Review queue' })).toBeVisible();

  // The blocked payment is in the open queue; open it.
  const row = page.locator('tr', { hasText: `₹19000.00 ${payerUpi}` });
  await expect(row).toContainText('BLOCK');
  await row.getByRole('link').last().click();

  // The reviewer gets the reasons the payer never saw.
  await expect(page.getByRole('heading', { name: 'Why the model flagged it' })).toBeVisible();
  await expect(page.locator('ul.shap li').first()).toBeVisible();
  await expect(page.locator('dl.facts')).toContainText('BLOCK');

  await page.getByPlaceholder('Note (optional)').fill('E2E: confirmed scam pattern');
  await page.getByRole('button', { name: 'Confirm fraud' }).click();
  await expect(page.getByRole('heading', { name: 'Resolution' })).toBeVisible();
  await expect(page.getByText('E2E: confirmed scam pattern')).toBeVisible();

  // It has left the open queue and is listed under confirmed fraud.
  await page.getByRole('link', { name: '← Queue' }).click();
  await expect(page.getByRole('button', { name: 'confirmed fraud' })).toHaveClass(/active/);
  await expect(page.locator('tr', { hasText: `₹19000.00 ${payerUpi}` })).toBeVisible();
});
