import { writeFileSync } from 'node:fs';
import { adminToken, api, gateway, until } from './api';
import { startStack } from './stack';
import { DATA_FILE, type TestData } from './tests/helpers';

/**
 * Runs once before the tests: starts the test stack (see stack.ts) and creates a hall, movies and a showtime
 * through the admin API (catalog-service), so the tests never depend on the demo data. global-teardown.ts removes
 * the whole stack again afterwards.
 */
export default async function globalSetup() {
  startStack();
  await waitForBackend();

  const admin = await adminToken();
  const runId = Date.now().toString(36);

  const hall = await api<{ id: string; name: string }>('POST', '/api/v1/halls', admin, {
    name: `E2E Sal ${runId}`,
    cinemaName: 'BioFlix E2E',
    city: 'Testby',
    rows: ['A', 'B', 'C'].map((label) => ({
      label,
      seats: [1, 2, 3, 4, 5, 6].map((number) => ({ number, type: 'STANDARD' })),
    })),
  });

  const movie = await api<{ id: string; title: string; slug: string }>('POST', '/api/v1/movies', admin, {
    title: `E2E Premiere ${runId}`,
    slug: `e2e-premiere-${runId}`,
    description: 'Created by the end-to-end tests.',
    durationMinutes: 100,
    ageRating: 'A',
    genres: ['Drama'],
    originalLanguage: 'da',
    status: 'NOW_SHOWING',
  });

  const comingSoon = await api<{ id: string; title: string; slug: string }>('POST', '/api/v1/movies', admin, {
    title: `E2E Kommer Snart ${runId}`,
    slug: `e2e-kommer-snart-${runId}`,
    description: 'Created by the end-to-end tests.',
    durationMinutes: 90,
    ageRating: 'AGE_7',
    genres: ['Family'],
    originalLanguage: 'da',
    releaseDate: new Date(Date.now() + 30 * 86_400_000).toISOString().slice(0, 10),
    status: 'COMING_SOON',
  });

  const startsAt = new Date(Date.now() + 2 * 86_400_000);
  startsAt.setUTCHours(18, 0, 0, 0);
  const showtime = await api<{ id: string }>('POST', '/api/v1/showtimes', admin, {
    movieId: movie.id,
    hallId: hall.id,
    startsAt: startsAt.toISOString(),
    format: 'TWO_D',
    language: 'da',
    subtitles: null,
    prices: { STANDARD: 12000 },
  });

  // booking-service reads the showtime from catalog over gRPC; make sure that works before any test starts
  await until(async () => (await fetch(`${gateway}/api/v1/bookings/showtimes/${showtime.id}/seats`)).ok,
    'booking-service to serve the new showtime\'s seat map');

  const data: TestData = {
    runId,
    gateway,
    movie: { id: movie.id, title: movie.title, slug: movie.slug },
    comingSoon: { id: comingSoon.id, title: comingSoon.title, slug: comingSoon.slug },
    hallName: hall.name,
    showtimeId: showtime.id,
  };
  writeFileSync(DATA_FILE, JSON.stringify(data, null, 2));
  console.log(`[e2e] run ${runId}: movie "${movie.title}", showtime ${showtime.id} in ${hall.name}`);
}

async function waitForBackend() {
  await until(async () => {
    const health = await fetch(`${gateway}/actuator/health`);
    const movies = await fetch(`${gateway}/api/v1/movies`);
    const token = await fetch(`${gateway}/api/v1/dev/token`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ sub: 'auth0|e2e-ping', email: 'e2e-ping@example.com', name: 'E2E Ping' }),
    });
    return health.ok && movies.ok && token.ok;
  }, `the backend behind ${gateway} to start`, 300_000);
}
