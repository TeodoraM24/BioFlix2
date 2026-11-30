export type AuthMode = 'dev' | 'auth0';

const env = import.meta.env;

export const config = {
  /** Empty = same origin (Vite proxy forwards /api to the gateway). */
  apiBaseUrl: (env.VITE_API_BASE_URL ?? '').replace(/\/$/, ''),
  authMode: (env.VITE_AUTH_MODE === 'auth0' ? 'auth0' : 'dev') as AuthMode,
  auth0: {
    domain: env.VITE_AUTH0_DOMAIN ?? '',
    clientId: env.VITE_AUTH0_CLIENT_ID ?? '',
    /** Must equal AUTH0_AUDIENCE in user-service. */
    audience: env.VITE_AUTH0_AUDIENCE ?? 'https://api.cinema.local',
  },
  /** Catalog stores all times in UTC and says "converted to Europe/Copenhagen only in the client". */
  timeZone: 'Europe/Copenhagen',
  locale: 'da-DK',
  /** Max seats per booking (UI limit only – booking-service has no limit). */
  maxSeatsPerBooking: 10,
} as const;
