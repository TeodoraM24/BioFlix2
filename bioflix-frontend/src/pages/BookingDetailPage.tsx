import { useState } from 'react';
import { Link, useParams } from 'react-router-dom';
import { isApiError } from '../api/client';
import { bookingApi, paymentApi, ticketApi } from '../api/endpoints';
import type { Booking, Payment } from '../api/types';
import { BookingSummary } from '../components/BookingSummary';
import { ErrorMessage } from '../components/ErrorMessage';
import { Loading } from '../components/Loading';
import { StatusBadge } from '../components/StatusBadge';
import { TicketCard } from '../components/TicketCard';
import { useAsync } from '../hooks/useAsync';
import { usePolling } from '../hooks/usePolling';
import { formatDateTime, formatMoney, humanize } from '../lib/format';

/**
 * GET /api/v1/bookings/{id} (owner or admin – 404 for others)
 * GET /api/v1/tickets/booking/{id}  (tickets appear shortly after CONFIRMED, via booking.confirmed event)
 * GET /api/payments/booking/{id}    (receipt / refund state)
 */
export function BookingDetailPage() {
  const { id: bookingId = '' } = useParams();
  const [cancelError, setCancelError] = useState<unknown>(null);
  const [cancelling, setCancelling] = useState(false);

  const booking = useAsync((signal) => bookingApi.get(bookingId, signal), [bookingId]);
  const b = booking.data;

  const tickets = usePolling(
    (signal) => ticketApi.forBooking(bookingId, signal),
    {
      intervalMs: 2000,
      timeoutMs: 30_000,
      // Tickets are created asynchronously after confirmation – keep polling until they show up
      stopWhen: (list) => list.length > 0 || b?.status !== 'CONFIRMED',
      retryOn404: true,
      enabled: !!b && (b.status === 'CONFIRMED' || b.status === 'CANCELLED'),
    },
    [bookingId, b?.status],
  );

  const payment = useAsync(
    async (signal): Promise<Payment | null> => {
      try {
        return await paymentApi.forBooking(bookingId, signal);
      } catch (e) {
        if (isApiError(e, 404)) return null;
        throw e;
      }
    },
    [bookingId, b?.status],
  );

  if (booking.loading && !b) return <Loading />;
  if (!b) {
    return (
      <div className="page narrow">
        <ErrorMessage error={booking.error ?? 'Booking not found'} onRetry={booking.reload} />
        <Link to="/bookings">← My bookings</Link>
      </div>
    );
  }

  const canCancel =
    (b.status === 'PENDING_PAYMENT' || b.status === 'CONFIRMED') && new Date(b.startsAt).getTime() > Date.now();

  const cancel = async () => {
    const message = b.paid
      ? 'Cancel this booking? You will be refunded and your tickets will be voided.'
      : 'Cancel this booking and release the seats?';
    if (!confirm(message)) return;
    setCancelling(true);
    setCancelError(null);
    try {
      const updated: Booking = await bookingApi.cancel(b.id);
      booking.setData(updated);
      tickets.restart();
      payment.reload();
    } catch (e) {
      setCancelError(e);
    } finally {
      setCancelling(false);
    }
  };

  return (
    <div className="page narrow">
      <Link to="/bookings" className="back-link">
        ← My bookings
      </Link>
      <h1>Booking</h1>
      <BookingSummary booking={b} />

      <dl className="details">
        <dt>Booking id</dt>
        <dd className="mono small">{b.id}</dd>
        <dt>Created</dt>
        <dd>{formatDateTime(b.createdAt)}</dd>
        {b.confirmedAt && (
          <>
            <dt>Confirmed</dt>
            <dd>{formatDateTime(b.confirmedAt)}</dd>
          </>
        )}
        {b.cancelledAt && (
          <>
            <dt>Cancelled</dt>
            <dd>
              {formatDateTime(b.cancelledAt)}
              {b.cancelReason ? ` · ${humanize(b.cancelReason)}` : ''}
            </dd>
          </>
        )}
        {payment.data && (
          <>
            <dt>Payment</dt>
            <dd>
              <StatusBadge status={payment.data.status} /> {formatMoney(payment.data.amount, payment.data.currency)}
              {payment.data.receiptNumber && <span className="muted small"> · receipt {payment.data.receiptNumber}</span>}
              {payment.data.receiptUrl && (
                <>
                  {' · '}
                  <a href={payment.data.receiptUrl} target="_blank" rel="noreferrer">
                    View receipt
                  </a>
                </>
              )}
            </dd>
          </>
        )}
      </dl>

      {b.status === 'PENDING_PAYMENT' && (
        <Link to={`/bookings/${b.id}/pay`} className="btn btn-primary">
          Continue to payment
        </Link>
      )}

      {(b.status === 'CONFIRMED' || (tickets.data && tickets.data.length > 0)) && (
        <section className="section">
          <h2>Tickets</h2>
          {tickets.polling && (!tickets.data || tickets.data.length === 0) && (
            <Loading label="Issuing your tickets…" />
          )}
          {tickets.timedOut && tickets.data?.length === 0 && (
            <p className="muted">
              Tickets are not ready yet.{' '}
              <button type="button" className="link-button" onClick={tickets.restart}>
                Check again
              </button>
            </p>
          )}
          <ErrorMessage error={tickets.error} onRetry={tickets.restart} />
          <div className="ticket-list">
            {tickets.data?.map((t) => <TicketCard key={t.id} ticket={t} showMovie={false} />)}
          </div>
        </section>
      )}

      <ErrorMessage error={cancelError} />
      {canCancel && (
        <button type="button" className="btn btn-danger" disabled={cancelling} onClick={cancel}>
          {cancelling ? 'Cancelling…' : 'Cancel booking'}
        </button>
      )}
    </div>
  );
}
