import { expect, test } from '@playwright/test';
import { seat, testData } from './helpers';

test.describe('Finding movies (no login needed)', () => {
  test('a movie that is showing is listed and its showtime leads to the seat map', async ({ page }) => {
    const { movie, hallName } = testData();

    await page.goto('/');
    await expect(page.getByRole('heading', { name: 'Movies', level: 1 })).toBeVisible();
    await page.getByRole('link', { name: new RegExp(movie.title) }).click();

    await expect(page).toHaveURL(new RegExp(`/movies/${movie.slug}$`));
    await expect(page.getByRole('heading', { name: movie.title, level: 1 })).toBeVisible();
    await expect(page.getByText('Now showing')).toBeVisible();

    const showtime = page.getByRole('link', { name: new RegExp(hallName) });
    await expect(showtime).toContainText('2D');
    await expect(showtime).toContainText('120,00');
    await showtime.click();

    await expect(page).toHaveURL(/\/showtimes\/[^/]+$/);
    await expect(page.getByRole('heading', { name: movie.title, level: 1 })).toBeVisible();
    await expect(page.getByText('SCREEN')).toBeVisible();
    await expect(seat(page, 'C', 6)).toBeEnabled();
    await expect(page.getByRole('button', { name: 'Log in to book' })).toBeDisabled();
  });

  test('coming soon movies are on their own tab', async ({ page }) => {
    const { movie, comingSoon } = testData();

    await page.goto('/');
    await expect(page.getByRole('link', { name: new RegExp(movie.title) })).toBeVisible();
    await expect(page.getByRole('link', { name: new RegExp(comingSoon.title) })).toHaveCount(0);

    await page.getByRole('button', { name: 'Coming soon' }).click();

    const card = page.getByRole('link', { name: new RegExp(comingSoon.title) });
    await expect(card).toBeVisible();
    await expect(card).toContainText('Premiere');
    await expect(page.getByRole('link', { name: new RegExp(movie.title) })).toHaveCount(0);
  });

  test('a coming soon movie has no showtimes yet', async ({ page }) => {
    await page.goto(`/movies/${testData().comingSoon.slug}`);

    await expect(page.getByRole('heading', { name: testData().comingSoon.title, level: 1 })).toBeVisible();
    await expect(page.getByText('No upcoming showtimes.')).toBeVisible();
  });

  test('an unknown movie shows an error with a way back', async ({ page }) => {
    await page.goto('/movies/this-movie-does-not-exist');

    await expect(page.getByRole('link', { name: '← Back to movies' })).toBeVisible();
  });
});
