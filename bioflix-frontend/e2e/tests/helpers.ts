import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { expect, type Locator, type Page } from '@playwright/test';

export const DATA_FILE = fileURLToPath(new URL('../.e2e-data.json', import.meta.url));

export interface TestData {
  runId: string;
  gateway: string;
  movie: { id: string; title: string; slug: string };
  comingSoon: { id: string; title: string; slug: string };
  hallName: string;
  showtimeId: string;
}

/** What global-setup.ts created for this run. */
export function testData(): TestData {
  return JSON.parse(readFileSync(DATA_FILE, 'utf8')) as TestData;
}

/** A new user every time, so tests never see each other's bookings. */
export function uniqueEmail(prefix: string): string {
  return `${prefix}-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 6)}@e2e.test`;
}

/** Dev login with any e-mail ("Or any e-mail" form). The first login creates the user in user-service. */
export async function loginWithEmail(page: Page, email: string, name: string) {
  if (!page.url().includes('/login')) {
    await page.goto('/login');
  }
  await page.getByLabel('E-mail').fill(email);
  await page.getByLabel('Name').fill(name);
  await page.getByRole('button', { name: 'Log in', exact: true }).click();
  await expectLoggedInAs(page, name);
}

/** One of the "Quick login" buttons: "Anna (customer)", "Bo (customer)" or "Admin". */
export async function quickLogin(page: Page, button: 'Anna (customer)' | 'Bo (customer)' | 'Admin') {
  await page.goto('/login');
  await page.getByRole('button', { name: button }).click();
  await expect(page.getByRole('button', { name: 'Log out' })).toBeVisible();
}

export async function expectLoggedInAs(page: Page, name: string) {
  await expect(page.getByRole('button', { name: 'Log out' })).toBeVisible();
  await expect(page.getByRole('banner').getByRole('link', { name })).toBeVisible();
}

/** A seat button on the seat map, e.g. seat(page, 'A', 1). Its title is "Row A, seat 1 · standard · …". */
export function seat(page: Page, row: string, number: number): Locator {
  return page.getByTitle(new RegExp(`^Row ${row}, seat ${number} ·`));
}

/** Picks seats on /showtimes/:id and presses "Reserve & pay". Ends on the payment page. */
export async function reserveSeats(page: Page, showtimeId: string, seats: [string, number][]) {
  await page.goto(`/showtimes/${showtimeId}`);
  for (const [row, number] of seats) {
    await seat(page, row, number).click();
    await expect(seat(page, row, number)).toHaveAttribute('aria-pressed', 'true');
  }
  await page.getByRole('button', { name: 'Reserve & pay' }).click();
  await expect(page).toHaveURL(/\/bookings\/[^/]+\/pay$/);
  await expect(page.getByRole('heading', { name: 'Payment' })).toBeVisible();
  return page.url().match(/\/bookings\/([^/]+)\/pay$/)![1];
}

/** The dev-mode payment buttons appear once payment-service has received booking.created. */
export async function simulatePayment(page: Page, outcome: 'successful' | 'failed') {
  const button = page.getByRole('button', { name: `Simulate ${outcome} payment` });
  await expect(button).toBeVisible();
  await button.click();
}
