import { useEffect, useMemo, useRef, useState } from 'react';
import { Link, useNavigate, useParams } from 'react-router-dom';
import { isApiError } from '../api/client';
import { bookingApi, catalogApi } from '../api/endpoints';
import type { SeatMap, Showtime } from '../api/types';
import { useAuth } from '../auth/AuthContext';
import { ErrorMessage } from '../components/ErrorMessage';
import { Loading } from '../components/Loading';
import { SeatMapView, seatKey } from '../components/SeatMapView';
import { useAsync } from '../hooks/useAsync';
import { config } from '../config';
import { FORMAT_LABEL, formatDateTime, formatMoney } from '../lib/format';

const pendingKey = (showtimeId: string) => `bioflix.pendingSeats.${showtimeId}`;

function newIdempotencyKey(): string {
  return crypto.randomUUID();
}

/**
 * Seat map is public: GET /api/v1/bookings/showtimes/{id}/seats.
 * Booking needs login: POST /api/v1/bookings with an Idempotency-Key (one per "Book" attempt for this selection),
 * so a double click or a retry after a network error never creates two bookings.
 */
export function SeatSelectionPage() {
  const { id: showtimeId = '' } = useParams();
  const navigate = useNavigate();
  const { isAuthenticated } = useAuth();

  const data = useAsync(
    async (signal): Promise<{ seatMap: SeatMap; showtime: Showtime | null }> => {
      const [seatMap, showtime] = await Promise.all([
        bookingApi.seatMap(showtimeId, signal),
        // Only for format/language/status – not fatal if it fails
        catalogApi.getShowtime(showtimeId, signal).catch(() => null),
      ]);
      return { seatMap, showtime };
    },
    [showtimeId],
  );

  const [selected, setSelected] = useState<Set<string>>(() => {
    try {
      const saved = sessionStorage.getItem(pendingKey(showtimeId));
      return new Set(saved ? (JSON.parse(saved) as string[]) : []);
    } catch {
      return new Set();
    }
  });
  const [submitting, setSubmitting] = useState(false);
  const [bookError, setBookError] = useState<unknown>(null);
  const idempotencyKey = useRef(newIdempotencyKey());

  // A different selection is a different request → new key (same key + other seats = 409).
  useEffect(() => {
    idempotencyKey.current = newIdempotencyKey();
  }, [selected]);

  // Drop seats from the saved selection that have since been taken
  const seatMap = data.data?.seatMap;
  useEffect(() => {
    if (!seatMap) return;
    const free = new Set<string>();
    for (const row of seatMap.rows) for (const s of row.seats) if (!s.taken) free.add(seatKey(row.label, s.number));
    setSelected((prev) => {
      const next = new Set([...prev].filter((k) => free.has(k)));
      return next.size === prev.size ? prev : next;
    });
  }, [seatMap]);

  const selectedSeats = useMemo(() => {
    if (!seatMap) return [];
    const list: { row: string; number: number; type: string; price: number }[] = [];
    for (const row of seatMap.rows) {
      for (const s of row.seats) {
        if (selected.has(seatKey(row.label, s.number))) {
          list.push({ row: row.label, number: s.number, type: s.type, price: s.price ?? seatMap.prices[s.type] ?? 0 });
        }
      }
    }
    return list;
  }, [seatMap, selected]);

  const total = selectedSeats.reduce((sum, s) => sum + s.price, 0);

  if (data.loading && !data.data) return <Loading label="Loading seat map…" />;
  if (data.error || !data.data || !seatMap) {
    return (
      <div className="page">
        <ErrorMessage error={data.error ?? 'Seat map not found'} onRetry={data.reload} />
        <Link to="/">← Back to movies</Link>
      </div>
    );
  }

  const { showtime } = data.data;
  const started = new Date(seatMap.startsAt).getTime() <= Date.now();
  const cancelled = showtime?.status === 'CANCELLED';
  const bookable = !started && !cancelled;

  const toggle = (row: string, number: number) => {
    setBookError(null);
    setSelected((prev) => {
      const next = new Set(prev);
      const key = seatKey(row, number);
      if (next.has(key)) next.delete(key);
      else if (next.size < config.maxSeatsPerBooking) next.add(key);
      return next;
    });
  };

  const book = async () => {
    if (!isAuthenticated) {
      // Keep the selection across the login round trip
      sessionStorage.setItem(pendingKey(showtimeId), JSON.stringify([...selected]));
      navigate('/login', { state: { from: `/showtimes/${showtimeId}` } });
      return;
    }
    setSubmitting(true);
    setBookError(null);
    try {
      const { booking } = await bookingApi.create(
        { showtimeId, seats: selectedSeats.map(({ row, number }) => ({ row, number })) },
        idempotencyKey.current,
      );
      sessionStorage.removeItem(pendingKey(showtimeId));
      navigate(`/bookings/${booking.id}/pay`);
    } catch (e) {
      setBookError(e);
      // 409 = someone else took a seat in the meantime → refresh the map
      if (isApiError(e, 409)) data.reload();
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <div className="page">
      <button type="button" className="back-link link-button" onClick={() => navigate(-1)}>
        ← Back
      </button>

      <div className="page-header">
        <div>
          <h1>{seatMap.movieTitle}</h1>
          <p className="muted">
            {formatDateTime(seatMap.startsAt)} · {seatMap.hallName}
            {showtime ? ` · ${showtime.cinemaName} · ${FORMAT_LABEL[showtime.format]} · ${showtime.language}` : ''}
            {showtime?.subtitles ? ` (sub: ${showtime.subtitles})` : ''}
          </p>
        </div>
      </div>

      {cancelled && <div className="alert alert-error">This showtime has been cancelled.</div>}
      {started && !cancelled && <div className="alert alert-warn">This showtime has already started.</div>}

      <div className="booking-layout">
        <SeatMapView seatMap={seatMap} selected={selected} onToggle={toggle} disabled={!bookable || submitting} />

        <aside className="summary card">
          <h3>Your seats</h3>
          {selectedSeats.length === 0 ? (
            <p className="muted small">Pick up to {config.maxSeatsPerBooking} seats on the map.</p>
          ) : (
            <ul className="seat-summary">
              {selectedSeats.map((s) => (
                <li key={seatKey(s.row, s.number)}>
                  <span>
                    Row {s.row}, seat {s.number}
                    {s.type !== 'STANDARD' && <span className="muted"> · {s.type.toLowerCase()}</span>}
                  </span>
                  <span>{formatMoney(s.price, seatMap.currency)}</span>
                </li>
              ))}
            </ul>
          )}
          <div className="summary-total">
            <span>Total</span>
            <strong>{formatMoney(total, seatMap.currency)}</strong>
          </div>
          <p className="muted small">Final prices are set by the cinema when you book.</p>

          <ErrorMessage error={bookError} />

          <button
            type="button"
            className="btn btn-primary btn-block"
            disabled={!bookable || selectedSeats.length === 0 || submitting}
            onClick={book}
          >
            {submitting ? 'Reserving…' : isAuthenticated ? 'Reserve & pay' : 'Log in to book'}
          </button>
        </aside>
      </div>
    </div>
  );
}
