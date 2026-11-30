import { Link, useSearchParams } from 'react-router-dom';
import { bookingApi } from '../api/endpoints';
import { BookingSummary } from '../components/BookingSummary';
import { ErrorMessage } from '../components/ErrorMessage';
import { Loading } from '../components/Loading';
import { usePolling } from '../hooks/usePolling';

/**
 * Stripe Checkout redirects here (payment-service: STRIPE_SUCCESS_URL / STRIPE_CANCEL_URL):
 *   /booking/success?bookingId=…   and   /booking/cancelled?bookingId=…
 * On success the webhook may arrive a few seconds after the redirect, so we poll until the booking is final.
 */
export function PaymentReturnPage({ outcome }: { outcome: 'success' | 'cancelled' }) {
  const [params] = useSearchParams();
  const bookingId = params.get('bookingId') ?? '';

  const booking = usePolling(
    (signal) => bookingApi.get(bookingId, signal),
    {
      intervalMs: 2000,
      timeoutMs: 60_000,
      stopWhen: (b) => outcome === 'cancelled' || b.status !== 'PENDING_PAYMENT',
      enabled: !!bookingId,
    },
    [bookingId, outcome],
  );

  if (!bookingId) {
    return (
      <div className="page narrow">
        <div className="alert alert-error">Missing bookingId in the URL.</div>
      </div>
    );
  }

  const b = booking.data;

  return (
    <div className="page narrow">
      <h1>{outcome === 'success' ? 'Thank you!' : 'Payment cancelled'}</h1>
      {!b && booking.polling && <Loading label="Loading booking…" />}
      <ErrorMessage error={booking.error} onRetry={booking.restart} />
      {b && <BookingSummary booking={b} />}

      {outcome === 'success' && b?.status === 'PENDING_PAYMENT' && (
        <>
          {booking.polling ? (
            <Loading label="Waiting for the payment confirmation from Stripe…" />
          ) : (
            <div className="alert alert-warn">
              We have not received the confirmation yet. It usually arrives within a minute.
              <button type="button" className="btn btn-small" onClick={booking.restart}>
                Check again
              </button>
            </div>
          )}
        </>
      )}

      {b?.status === 'CONFIRMED' && (
        <div className="alert alert-ok">
          Your booking is confirmed. Tickets are on their way to your e-mail too.
          <div className="btn-row">
            <Link className="btn btn-primary" to={`/bookings/${b.id}`}>
              View tickets
            </Link>
          </div>
        </div>
      )}

      {outcome === 'cancelled' && b?.status === 'PENDING_PAYMENT' && (
        <div className="alert alert-warn">
          You left the payment page. Your seats are still held for a little while.
          <div className="btn-row">
            <Link className="btn btn-primary" to={`/bookings/${b.id}/pay`}>
              Back to payment
            </Link>
          </div>
        </div>
      )}

      {(b?.status === 'CANCELLED' || b?.status === 'EXPIRED') && (
        <div className="alert alert-error">
          This booking is no longer active.{' '}
          <Link to={`/showtimes/${b.showtimeId}`}>Pick seats again</Link>
        </div>
      )}
    </div>
  );
}
