import { apiBlob, apiRequest, apiRequestWithHeaders, query } from './client';
import type {
  Booking,
  BookingStatus,
  CreateBookingRequest,
  DevTokenRequest,
  DevTokenResponse,
  Hall,
  HallRequest,
  Movie,
  MovieRequest,
  MovieStatus,
  Notification,
  NotificationStatus,
  Payment,
  PaymentStatus,
  Role,
  ScanRequest,
  SeatMap,
  Showtime,
  ShowtimeRequest,
  Ticket,
  UpdateUserRequest,
  UserResponse,
} from './types';

const enc = encodeURIComponent;

// ================================================================ user-service (gateway route: auth "none",
// user-service validates the JWT itself – so we still send the token)

export const userApi = {
  /** Dev profile only. Users with email admin@bioflix.local become ADMIN. */
  devToken: (req: DevTokenRequest) =>
    apiRequest<DevTokenResponse>('/api/v1/dev/token', { method: 'POST', body: req, auth: 'none' }),

  /** Creates the user on first call (and publishes user.registered → welcome mail). */
  me: (signal?: AbortSignal) => apiRequest<UserResponse>('/api/v1/users/me', { signal }),
  updateMe: (req: UpdateUserRequest) => apiRequest<UserResponse>('/api/v1/users/me', { method: 'PUT', body: req }),
  deleteMe: () => apiRequest<void>('/api/v1/users/me', { method: 'DELETE' }),

  // ADMIN
  list: (signal?: AbortSignal) => apiRequest<UserResponse[]>('/api/v1/users', { signal }),
  get: (id: string) => apiRequest<UserResponse>(`/api/v1/users/${enc(id)}`),
  changeRole: (id: string, role: Role) =>
    apiRequest<UserResponse>(`/api/v1/users/${enc(id)}/role`, { method: 'PUT', body: { role } }),
  delete: (id: string) => apiRequest<void>(`/api/v1/users/${enc(id)}`, { method: 'DELETE' }),
};

// ================================================================ catalog-service
// GET = public (auth optional at the gateway). POST/PUT/DELETE = token required + catalog checks ADMIN.

export const catalogApi = {
  listMovies: (status?: MovieStatus, signal?: AbortSignal) =>
    apiRequest<Movie[]>(`/api/v1/movies${query({ status })}`, { auth: 'optional', signal }),
  getMovie: (id: string, signal?: AbortSignal) =>
    apiRequest<Movie>(`/api/v1/movies/${enc(id)}`, { auth: 'optional', signal }),
  getMovieBySlug: (slug: string, signal?: AbortSignal) =>
    apiRequest<Movie>(`/api/v1/movies/slug/${enc(slug)}`, { auth: 'optional', signal }),
  createMovie: (req: MovieRequest) => apiRequest<Movie>('/api/v1/movies', { method: 'POST', body: req }),
  updateMovie: (id: string, req: MovieRequest) =>
    apiRequest<Movie>(`/api/v1/movies/${enc(id)}`, { method: 'PUT', body: req }),
  deleteMovie: (id: string) => apiRequest<void>(`/api/v1/movies/${enc(id)}`, { method: 'DELETE' }),

  listShowtimesForMovie: (movieId: string, signal?: AbortSignal) =>
    apiRequest<Showtime[]>(`/api/v1/movies/${enc(movieId)}/showtimes`, { auth: 'optional', signal }),
  getShowtime: (id: string, signal?: AbortSignal) =>
    apiRequest<Showtime>(`/api/v1/showtimes/${enc(id)}`, { auth: 'optional', signal }),
  createShowtime: (req: ShowtimeRequest) =>
    apiRequest<Showtime>('/api/v1/showtimes', { method: 'POST', body: req }),
  cancelShowtime: (id: string) =>
    apiRequest<Showtime>(`/api/v1/showtimes/${enc(id)}/cancel`, { method: 'POST' }),

  listHalls: (city?: string, signal?: AbortSignal) =>
    apiRequest<Hall[]>(`/api/v1/halls${query({ city })}`, { auth: 'optional', signal }),
  getHall: (id: string) => apiRequest<Hall>(`/api/v1/halls/${enc(id)}`, { auth: 'optional' }),
  createHall: (req: HallRequest) => apiRequest<Hall>('/api/v1/halls', { method: 'POST', body: req }),
};

// ================================================================ booking-service
// NOTE: booking-service's controller is mapped to /api/v1/bookings. The original gateway only routed
// /api/bookings/** (without a rewrite), so use the patched gateway application.yml that adds /api/v1/bookings/**.

const BOOKINGS = '/api/v1/bookings';

export const bookingApi = {
  /** Public seat map: hall layout from catalog + taken seats. */
  seatMap: (showtimeId: string, signal?: AbortSignal) =>
    apiRequest<SeatMap>(`${BOOKINGS}/showtimes/${enc(showtimeId)}/seats`, { auth: 'optional', signal }),

  /**
   * Reserve seats → 201 PENDING_PAYMENT. Send the same Idempotency-Key on retries/double clicks to get the same
   * booking back (header Idempotent-Replayed: true). Same key with different seats → 409.
   */
  create: async (req: CreateBookingRequest, idempotencyKey: string) => {
    const { data, headers } = await apiRequestWithHeaders<Booking>(BOOKINGS, {
      method: 'POST',
      body: req,
      headers: { 'Idempotency-Key': idempotencyKey },
    });
    return { booking: data, replayed: headers.get('Idempotent-Replayed') === 'true' };
  },
  mine: (signal?: AbortSignal) => apiRequest<Booking[]>(`${BOOKINGS}/me`, { signal }),
  get: (id: string, signal?: AbortSignal) => apiRequest<Booking>(`${BOOKINGS}/${enc(id)}`, { signal }),
  /** Idempotent. Paid bookings are refunded by payment-service. */
  cancel: (id: string) => apiRequest<Booking>(`${BOOKINGS}/${enc(id)}/cancel`, { method: 'POST' }),
  /** ADMIN */
  list: (status?: BookingStatus, limit?: number, signal?: AbortSignal) =>
    apiRequest<Booking[]>(`${BOOKINGS}${query({ status, limit })}`, { signal }),
};

// ================================================================ payment-service

const PAYMENTS = '/api/v1/payments';

export const paymentApi = {
  /**
   * Call right after creating a booking. 404 until payment-service has consumed booking.created – retry.
   * Creates the Stripe Checkout session on first call; redirect the browser to checkoutUrl.
   */
  forBooking: (bookingId: string, signal?: AbortSignal) =>
    apiRequest<Payment>(`${PAYMENTS}/booking/${enc(bookingId)}`, { signal }),
  mine: (signal?: AbortSignal) => apiRequest<Payment[]>(`${PAYMENTS}/me`, { signal }),
  /** ADMIN */
  list: (status?: PaymentStatus, limit?: number, signal?: AbortSignal) =>
    apiRequest<Payment[]>(`${PAYMENTS}${query({ status, limit })}`, { signal }),

  /** Dev mode only (STRIPE_ENABLED=false): simulate the Stripe result. */
  devSucceed: (bookingId: string) =>
    apiRequest<Payment>(`${PAYMENTS}/dev/${enc(bookingId)}/succeed`, { method: 'POST' }),
  devFail: (bookingId: string) => apiRequest<Payment>(`${PAYMENTS}/dev/${enc(bookingId)}/fail`, { method: 'POST' }),
};

/**
 * In dev mode payment-service returns a fake checkoutUrl pointing at its own dev endpoint (not reachable).
 * Matches both /api/v1/payments/dev/ and the old /api/payments/dev/, so it works with old and new payment-service.
 */
export function isDevCheckoutUrl(url: string | null | undefined): boolean {
  return !!url && /\/api\/(v1\/)?payments\/dev\//.test(url);
}

// ================================================================ ticket-service

export const ticketApi = {
  mine: (signal?: AbortSignal) => apiRequest<Ticket[]>('/api/v1/tickets/me', { signal }),
  forBooking: (bookingId: string, signal?: AbortSignal) =>
    apiRequest<Ticket[]>(`/api/v1/tickets/booking/${enc(bookingId)}`, { signal }),
  get: (id: string) => apiRequest<Ticket>(`/api/v1/tickets/${enc(id)}`),
  /** PNG – needs the token, so it can't be used directly as <img src>. */
  qr: (qrUrl: string, signal?: AbortSignal) => apiBlob(qrUrl, { signal }),
  /** ADMIN (door scanner) */
  scan: (req: ScanRequest) => apiRequest<Ticket>('/api/v1/tickets/scan', { method: 'POST', body: req }),
};

// ================================================================ notification-service

export const notificationApi = {
  mine: (signal?: AbortSignal) => apiRequest<Notification[]>('/api/v1/notifications/me', { signal }),
  get: (id: string) => apiRequest<Notification>(`/api/v1/notifications/${enc(id)}`),
  /** ADMIN: latest 100 */
  list: (status?: NotificationStatus, signal?: AbortSignal) =>
    apiRequest<Notification[]>(`/api/v1/notifications${query({ status })}`, { signal }),
  /** ADMIN */
  forUser: (userId: string, signal?: AbortSignal) =>
    apiRequest<Notification[]>(`/api/v1/notifications/users/${enc(userId)}`, { signal }),
};
