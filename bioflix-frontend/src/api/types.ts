// TypeScript mirrors of the Java DTOs in each microservice.
// Instants are ISO-8601 strings in UTC. Money is always in øre (13500 = 135,00 kr).

// ---------------------------------------------------------------- user-service

export type Role = 'CUSTOMER' | 'ADMIN';

/** bioflix.user.dto.UserResponse */
export interface UserResponse {
  id: string;
  email: string;
  fullName: string;
  phone: string | null;
  smsOptIn: boolean;
  role: Role;
  createdAt: string;
}

/** bioflix.user.dto.UpdateUserRequest – PUT /api/v1/users/me */
export interface UpdateUserRequest {
  email: string;
  fullName: string;
  phone?: string | null;
  smsOptIn?: boolean;
}

/** POST /api/v1/dev/token (dev profile only) */
export interface DevTokenRequest {
  sub: string;
  email?: string;
  name?: string;
}

export interface DevTokenResponse {
  access_token: string;
  token_type: 'Bearer';
  expires_in: number;
}

// ---------------------------------------------------------------- catalog-service

export type AgeRating = 'A' | 'AGE_7' | 'AGE_11' | 'AGE_15';
export type MovieStatus = 'COMING_SOON' | 'NOW_SHOWING' | 'ARCHIVED';
export type SeatType = 'STANDARD' | 'VIP' | 'WHEELCHAIR';
export type ShowFormat = 'TWO_D' | 'THREE_D' | 'IMAX';
export type ShowtimeStatus = 'SCHEDULED' | 'CANCELLED';

export const AGE_RATINGS: AgeRating[] = ['A', 'AGE_7', 'AGE_11', 'AGE_15'];
export const MOVIE_STATUSES: MovieStatus[] = ['NOW_SHOWING', 'COMING_SOON', 'ARCHIVED'];
export const SEAT_TYPES: SeatType[] = ['STANDARD', 'VIP', 'WHEELCHAIR'];
export const SHOW_FORMATS: ShowFormat[] = ['TWO_D', 'THREE_D', 'IMAX'];

/** bioflix.catalog.dto.MovieResponse */
export interface Movie {
  id: string;
  title: string;
  slug: string;
  description: string | null;
  durationMinutes: number;
  ageRating: AgeRating;
  genres: string[] | null;
  originalLanguage: string | null;
  /** LocalDate, e.g. "2026-12-01" */
  releaseDate: string | null;
  posterUrl: string | null;
  status: MovieStatus;
}

/** bioflix.catalog.dto.MovieRequest */
export interface MovieRequest {
  title: string;
  slug: string;
  description?: string | null;
  durationMinutes: number;
  ageRating: AgeRating;
  genres?: string[];
  originalLanguage?: string | null;
  releaseDate?: string | null;
  posterUrl?: string | null;
  status: MovieStatus;
}

export interface HallSeat {
  number: number;
  type: SeatType;
}

export interface HallRow {
  label: string;
  seats: HallSeat[];
}

/** bioflix.catalog.dto.HallResponse */
export interface Hall {
  id: string;
  name: string;
  cinemaName: string;
  city: string;
  capacity: number;
  rows: HallRow[];
}

/** bioflix.catalog.dto.HallRequest */
export interface HallRequest {
  name: string;
  cinemaName: string;
  city: string;
  rows: HallRow[];
}

/** bioflix.catalog.dto.ShowtimeResponse */
export interface Showtime {
  id: string;
  movieId: string;
  movieTitle: string;
  hallId: string;
  hallName: string;
  cinemaName: string;
  startsAt: string;
  endsAt: string;
  format: ShowFormat;
  language: string;
  subtitles: string | null;
  prices: Partial<Record<SeatType, number>>;
  currency: string;
  status: ShowtimeStatus;
}

/** bioflix.catalog.dto.ShowtimeRequest – startsAt must be in the future */
export interface ShowtimeRequest {
  movieId: string;
  hallId: string;
  startsAt: string;
  format: ShowFormat;
  language: string;
  subtitles?: string | null;
  prices: Partial<Record<SeatType, number>>;
}

// ---------------------------------------------------------------- booking-service

export type BookingStatus = 'PENDING_PAYMENT' | 'CONFIRMED' | 'CANCELLED' | 'EXPIRED';
export type CancelReason = 'USER' | 'PAYMENT_FAILED' | 'EXPIRED' | 'SHOWTIME_CANCELLED';
export const BOOKING_STATUSES: BookingStatus[] = ['PENDING_PAYMENT', 'CONFIRMED', 'CANCELLED', 'EXPIRED'];

export interface BookingSeat {
  row: string;
  number: number;
  type: string;
  price: number;
}

/** bioflix.booking.dto.BookingResponse */
export interface Booking {
  id: string;
  userId: string;
  showtimeId: string;
  movieTitle: string;
  hallName: string;
  startsAt: string;
  status: BookingStatus;
  seats: BookingSeat[];
  totalAmount: number;
  currency: string;
  expiresAt: string | null;
  createdAt: string;
  confirmedAt: string | null;
  cancelledAt: string | null;
  cancelReason: CancelReason | null;
  paid: boolean;
}

/** bioflix.booking.dto.CreateBookingRequest */
export interface CreateBookingRequest {
  showtimeId: string;
  seats: { row: string; number: number }[];
}

export interface SeatMapSeat {
  number: number;
  type: string;
  price: number | null;
  taken: boolean;
}

export interface SeatMapRow {
  label: string;
  seats: SeatMapSeat[];
}

/** bioflix.booking.dto.SeatMapResponse */
export interface SeatMap {
  showtimeId: string;
  movieTitle: string;
  hallName: string;
  startsAt: string;
  currency: string;
  prices: Record<string, number>;
  rows: SeatMapRow[];
}

// ---------------------------------------------------------------- payment-service

export type PaymentStatus = 'PENDING' | 'COMPLETED' | 'FAILED' | 'CANCELLED' | 'REFUNDED';
export const PAYMENT_STATUSES: PaymentStatus[] = ['PENDING', 'COMPLETED', 'FAILED', 'CANCELLED', 'REFUNDED'];

/** bioflix.payment.dto.PaymentResponse */
export interface Payment {
  id: string;
  bookingId: string;
  userId: string;
  amount: number;
  currency: string;
  status: PaymentStatus;
  /** Only set while PENDING and the Stripe Checkout link is still valid. */
  checkoutUrl: string | null;
  checkoutExpiresAt: string | null;
  receiptNumber: string | null;
  receiptUrl: string | null;
  failureReason: string | null;
  createdAt: string;
  completedAt: string | null;
}

// ---------------------------------------------------------------- ticket-service

export type TicketStatus = 'VALID' | 'SCANNED' | 'VOID';

/** bioflix.ticket.dto.TicketResponse */
export interface Ticket {
  id: string;
  ticketNumber: string;
  bookingId: string;
  showtimeId: string;
  movieTitle: string;
  hallName: string;
  startsAt: string;
  seat: { row: string; number: number; type: string };
  status: TicketStatus;
  /** Relative path, e.g. /api/v1/tickets/{id}/qr – requires the Bearer token. */
  qrUrl: string;
  issuedAt: string;
  scannedAt: string | null;
  voidedAt: string | null;
}

/** bioflix.ticket.dto.ScanRequest */
export interface ScanRequest {
  qrToken: string;
  showtimeId?: string;
}

// ---------------------------------------------------------------- notification-service

export type NotificationStatus = 'QUEUED' | 'DISPATCHED' | 'SENT' | 'FAILED';
export const NOTIFICATION_STATUSES: NotificationStatus[] = ['QUEUED', 'DISPATCHED', 'SENT', 'FAILED'];

/** bioflix.notification.dto.NotificationResponse */
export interface Notification {
  id: string;
  userId: string;
  template:
    | 'WELCOME'
    | 'BOOKING_CONFIRMED'
    | 'BOOKING_CANCELLED'
    | 'PAYMENT_COMPLETED'
    | 'PAYMENT_FAILED'
    | 'PAYMENT_REFUNDED'
    | 'TICKET_ISSUED';
  channel: 'EMAIL' | 'SMS';
  recipient: string;
  subject: string | null;
  status: NotificationStatus;
  attempts: number;
  providerMessageId: string | null;
  lastError: string | null;
  triggerEventId: string | null;
  triggerEventType: string | null;
  correlationId: string | null;
  createdAt: string;
  sentAt: string | null;
}

// ---------------------------------------------------------------- errors

/** RFC 9457 problem details – what every service (and the gateway) returns on errors. */
export interface ProblemDetail {
  type?: string;
  title?: string;
  status?: number;
  detail?: string;
  instance?: string;
  /** Validation errors: booking/catalog use a field → message map, user-service may use a list. */
  errors?: Record<string, string> | string[];
}
