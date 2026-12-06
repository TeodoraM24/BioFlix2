import { expect, test } from '@playwright/test';
import {
  loginWithEmail,
  reserveSeats,
  seat,
  simulatePayment,
  testData,
  uniqueEmail,
} from './helpers';

// Seats in the run's showtime (hall with rows A–C, seats 1–6, 120 kr. each), one set per test:
//   A1+A2 buy · B1 failed payment · B2 cancel · B4 abandoned · C1 login on the way · C3 conflict
//   (C6 is checked as free in movies.spec.ts, so no test here books it)

test.describe('Reserving seats, paying and finding the tickets', () => {
  test('a customer buys two seats and finds the tickets afterwards', async ({ page, browser }) => {
    const { movie, showtimeId, hallName } = testData();
    await loginWithEmail(page, uniqueEmail('buyer'), 'Karl Køber');

    // Reserve: the summary shows the chosen seats and the total
    await page.goto(`/showtimes/${showtimeId}`);
    await seat(page, 'A', 1).click();
    await seat(page, 'A', 2).click();
    const summary = page.locator('.summary');
    await expect(summary).toContainText('Row A, seat 1');
    await expect(summary).toContainText('Row A, seat 2');
    await expect(summary).toContainText('240,00');
    await page.getByRole('button', { name: 'Reserve & pay' }).click();

    // Payment page: booking is held while the customer pays
    await expect(page).toHaveURL(/\/bookings\/[^/]+\/pay$/);
    await expect(page.locator('.booking-summary')).toContainText('Pending payment');
    await expect(page.locator('.booking-summary')).toContainText('A1');
    await expect(page.locator('.booking-summary')).toContainText('A2');
    await expect(page.getByRole('heading', { name: /Pay 240,00/ })).toBeVisible();

    // Pay (dev mode simulates Stripe) → payment.completed → booking CONFIRMED
    await simulatePayment(page, 'successful');
    await expect(page.getByText(/Payment received – your booking is confirmed!/)).toBeVisible();
    await expect(page.locator('.booking-summary')).toContainText('Confirmed');

    // booking.confirmed → ticket-service issues one ticket per seat
    await page.getByRole('link', { name: 'View tickets' }).click();
    const tickets = page.locator('.ticket');
    await expect(tickets).toHaveCount(2);
    // Match "Seat A1", not just "A1" – a random ticket number like TK-7KPV-XA24 can contain "A2"
    await expect(tickets.filter({ hasText: /Seat A1(?!\d)/ })).toContainText('Valid');
    await expect(tickets.filter({ hasText: /Seat A2(?!\d)/ })).toContainText('Valid');
    await expect(page.getByRole('img', { name: /QR code for ticket/ })).toHaveCount(2);
    await expect(page.getByText(/Completed/)).toBeVisible();

    // "Tickets" in the menu lists them with the movie title
    await page.getByRole('navigation').getByRole('link', { name: 'Tickets' }).click();
    await expect(page.getByRole('heading', { name: 'Upcoming' })).toBeVisible();
    const myTickets = page.locator('.ticket');
    await expect(myTickets).toHaveCount(2);
    await expect(myTickets.first()).toContainText(movie.title);
    await expect(myTickets.first()).toContainText(hallName);

    // "My bookings" shows the booking as confirmed
    await page.getByRole('navigation').getByRole('link', { name: 'My bookings' }).click();
    const booking = page.locator('.list-item', { hasText: movie.title });
    await expect(booking).toContainText('Confirmed');
    await expect(booking).toContainText('A1, A2');

    // Everyone else now sees the two seats as taken
    const someoneElse = await browser.newPage();
    await someoneElse.goto(`/showtimes/${showtimeId}`);
    await expect(seat(someoneElse, 'A', 1)).toBeDisabled();
    await expect(seat(someoneElse, 'A', 1)).toHaveAttribute('title', /taken/);
    await expect(seat(someoneElse, 'A', 2)).toBeDisabled();
    await expect(seat(someoneElse, 'A', 3)).toBeEnabled();
    await someoneElse.close();
  });

  test('a failed payment cancels the booking and frees the seat', async ({ page }) => {
    const { showtimeId } = testData();
    await loginWithEmail(page, uniqueEmail('declined'), 'Afvist Kort');
    await reserveSeats(page, showtimeId, [['B', 1]]);

    await simulatePayment(page, 'failed');

    await expect(page.getByText(/This booking is cancelled \(payment failed\)/)).toBeVisible();
    await expect(page.getByRole('link', { name: 'Pick seats again' })).toBeVisible();
    await page.getByRole('link', { name: 'Pick seats again' }).click();
    await expect(seat(page, 'B', 1)).toBeEnabled();
    await expect(page.locator('.ticket')).toHaveCount(0);
  });

  test('a customer can cancel a reservation before paying', async ({ page }) => {
    const { showtimeId } = testData();
    await loginWithEmail(page, uniqueEmail('regret'), 'Fortryder Kunde');
    await reserveSeats(page, showtimeId, [['B', 2]]);

    page.once('dialog', (dialog) => dialog.accept());
    await page.getByRole('button', { name: 'Cancel booking' }).click();

    await expect(page.getByText(/This booking is cancelled/)).toBeVisible();
    await page.goto(`/showtimes/${showtimeId}`);
    await expect(seat(page, 'B', 2)).toBeEnabled();
  });

  test('an unpaid reservation waits under "My bookings" with "Pay now"', async ({ page }) => {
    const { movie, showtimeId } = testData();
    await loginWithEmail(page, uniqueEmail('later'), 'Senere Betaler');
    const bookingId = await reserveSeats(page, showtimeId, [['B', 4]]);

    await page.getByRole('navigation').getByRole('link', { name: 'My bookings' }).click();
    const booking = page.locator('.list-item', { hasText: movie.title });
    await expect(booking).toContainText('Pending payment');
    await booking.getByRole('link', { name: 'Pay now' }).click();

    await expect(page).toHaveURL(new RegExp(`/bookings/${bookingId}/pay$`));
    await expect(page.getByRole('button', { name: 'Simulate successful payment' })).toBeVisible();

    // Clean up: release the seat
    page.once('dialog', (dialog) => dialog.accept());
    await page.getByRole('button', { name: 'Cancel booking' }).click();
    await expect(page.getByText(/This booking is cancelled/)).toBeVisible();
  });

  test('a visitor picks a seat, logs in on the way and keeps the selection', async ({ page }) => {
    const { showtimeId } = testData();

    await page.goto(`/showtimes/${showtimeId}`);
    await seat(page, 'C', 1).click();
    await page.getByRole('button', { name: 'Log in to book' }).click();
    await expect(page).toHaveURL(/\/login$/);

    await loginWithEmail(page, uniqueEmail('visitor'), 'Besøgende Kunde');

    await expect(page).toHaveURL(new RegExp(`/showtimes/${showtimeId}$`));
    await expect(seat(page, 'C', 1)).toHaveAttribute('aria-pressed', 'true');
    await page.getByRole('button', { name: 'Reserve & pay' }).click();
    await expect(page).toHaveURL(/\/bookings\/[^/]+\/pay$/);
    await expect(page.locator('.booking-summary')).toContainText('C1');

    page.once('dialog', (dialog) => dialog.accept());
    await page.getByRole('button', { name: 'Cancel booking' }).click();
    await expect(page.getByText(/This booking is cancelled/)).toBeVisible();
  });

  test('two customers want the same seat – only the first gets it', async ({ page, browser }) => {
    const { showtimeId } = testData();

    // Second customer opens the seat map and picks C3 first, but has not pressed the button yet
    const secondContext = await browser.newContext();
    const second = await secondContext.newPage();
    await loginWithEmail(second, uniqueEmail('slow'), 'Langsom Kunde');
    await second.goto(`/showtimes/${showtimeId}`);
    await seat(second, 'C', 3).click();

    // First customer books C3
    await loginWithEmail(page, uniqueEmail('fast'), 'Hurtig Kunde');
    await reserveSeats(page, showtimeId, [['C', 3]]);

    // Second customer presses the button: booking-service says 409 and the seat map is refreshed
    await second.getByRole('button', { name: 'Reserve & pay' }).click();
    await expect(second).toHaveURL(new RegExp(`/showtimes/${showtimeId}$`));
    await expect(seat(second, 'C', 3)).toBeDisabled();
    await expect(second.getByRole('button', { name: 'Reserve & pay' })).toBeDisabled();
    await secondContext.close();

    page.once('dialog', (dialog) => dialog.accept());
    await page.getByRole('button', { name: 'Cancel booking' }).click();
    await expect(page.getByText(/This booking is cancelled/)).toBeVisible();
  });
});
