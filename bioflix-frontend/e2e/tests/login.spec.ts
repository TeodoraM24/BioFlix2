import { expect, test } from '@playwright/test';
import { expectLoggedInAs, loginWithEmail, quickLogin, testData, uniqueEmail } from './helpers';

test.describe('Login', () => {
  test('a new customer logs in with an e-mail and gets a profile and a welcome e-mail', async ({ page }) => {
    const email = uniqueEmail('new');

    await loginWithEmail(page, email, 'Nina Ny');

    const nav = page.getByRole('navigation');
    await expect(nav.getByRole('link', { name: 'My bookings' })).toBeVisible();
    await expect(nav.getByRole('link', { name: 'Tickets' })).toBeVisible();
    await expect(nav.getByRole('link', { name: 'Admin' })).toHaveCount(0);

    await page.getByRole('banner').getByRole('link', { name: 'Nina Ny' }).click();
    await expect(page.getByRole('heading', { name: 'Profile' })).toBeVisible();
    await expect(page.locator('input[type="email"]')).toHaveValue(email);

    // user-service publishes user.registered → notification-service sends the welcome e-mail
    await expect(async () => {
      await page.goto('/notifications');
      await expect(page.getByRole('cell', { name: 'Velkommen til BioFlix' })).toBeVisible({ timeout: 2_000 });
    }).toPass({ timeout: 45_000 });
  });

  test('customer quick login shows the customer menu', async ({ page }) => {
    await quickLogin(page, 'Anna (customer)');

    await expect(page.getByRole('navigation').getByRole('link', { name: 'Tickets' })).toBeVisible();
    await expect(page.getByRole('navigation').getByRole('link', { name: 'Admin' })).toHaveCount(0);
  });

  test('admin quick login gives access to the admin pages', async ({ page }) => {
    await quickLogin(page, 'Admin');

    await page.getByRole('navigation').getByRole('link', { name: 'Admin' }).click();
    await expect(page).toHaveURL(/\/admin\/movies$/);
    await expect(page.getByRole('heading', { name: 'Admin', level: 1 })).toBeVisible();
    await expect(page.getByText(testData().movie.title)).toBeVisible();
  });

  test('a customer is kept out of the admin pages', async ({ page }) => {
    await loginWithEmail(page, uniqueEmail('nosy'), 'Nysgerrig Kunde');

    await page.goto('/admin/movies');

    await expect(page.getByText('This area is for administrators only.')).toBeVisible();
  });

  test('a protected page sends you to login and back again afterwards', async ({ page }) => {
    await page.goto('/tickets');
    await expect(page).toHaveURL(/\/login$/);

    await loginWithEmail(page, uniqueEmail('back'), 'Tilbage Igen');

    await expect(page).toHaveURL(/\/tickets$/);
    await expect(page.getByRole('heading', { name: 'My tickets' })).toBeVisible();
  });

  test('logging out removes access to your pages', async ({ page }) => {
    await loginWithEmail(page, uniqueEmail('bye'), 'Farvel Kunde');

    await page.getByRole('button', { name: 'Log out' }).click();

    await expect(page.getByRole('banner').getByRole('link', { name: 'Log in' })).toBeVisible();
    await expect(page.getByRole('navigation').getByRole('link', { name: 'My bookings' })).toHaveCount(0);
    await page.goto('/bookings');
    await expect(page).toHaveURL(/\/login$/);
  });

  test('the same e-mail logs in to the same account again', async ({ page }) => {
    const email = uniqueEmail('again');
    await loginWithEmail(page, email, 'Gentagen Kunde');
    await page.getByRole('button', { name: 'Log out' }).click();

    await loginWithEmail(page, email, 'Gentagen Kunde');

    await expectLoggedInAs(page, 'Gentagen Kunde');
  });
});
