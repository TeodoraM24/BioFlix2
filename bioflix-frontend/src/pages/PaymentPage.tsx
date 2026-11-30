import { useState } from 'react';
import { Link, useParams } from 'react-router-dom';
import { bookingApi, isDevCheckoutUrl, paymentApi } from '../api/endpoints';
import type { Booking } from '../api/types';
import { BookingSummary } from '../components/BookingSummary';
import { Countdown } from '../components/Countdown';
import { ErrorMessage } from '../components/ErrorMessage';
import { Loading } from '../components/Loading';
import { StatusBadge } from '../components/StatusBadge';
import { usePolling } from '../hooks/usePolling';
import { formatMoney, humanize } from '../lib/format';

const isFinal = (b: Booking) => b.status !== 'PENDING_PAYMENT';

/**
 * Flow after POST /api/v1/bookings (status PENDING_PAYMENT):
 *  1. booking-service publishes booking.created → payment-service creates the payment (a moment later).
 *  2. GET /api/payments/booking/{id} answers 404 until then → we poll.
 *  3. Real Stripe: redirect to checkoutUrl; Stripe sends the user back to /booking/success|cancelled.
 *     Dev mode (STRIPE_ENABLED=false): simulate with POST /api/payments/dev/{id}/succeed|fail.
 *  4. payment.completed → booking CONFIRMED → ticket-service issues tickets.
 */
export function PaymentPage() {
  const { id: bookingId = '' } = useParams();
  const [actionError, setActionError] = useState<unknown>(null);
  const [busy, setBusy] = useState<'pay' | 'succeed' | 'fail' | 'cancel' | null>(null);

  const booking = usePolling((signal) => bookingApi.get(bookingId, signal), { intervalMs: 2500, stopWhen: isFinal }, [
    bookingId,
  ]);

  const pending = booking.data?.status === 'PENDING_PAYMENT';

  const payment = usePolling(
    (signal) => paymentApi.forBooking(bookingId, signal),
    {
      intervalMs: 1500,
      retryOn404: true,
      timeoutMs: 30_000,
      stopWhen: (p) => p.status !== 'PENDING' || !!p.checkoutUrl,
      enabled: pending,
    },
    [bookingId],
  );

  const run = async (kind: 'succeed' | 'fail' | 'cancel') => {
    setBusy(kind);
    setActionError(null);
    try {
      if (kind === 'succeed') await paymentApi.devSucceed(bookingId);
      else if (kind === 'fail') await paymentApi.devFail(bookingId);
      else await bookingApi.cancel(bookingId);
      booking.restart();
    } catch (e) {
      setActionError(e);
    } finally {
      setBusy(null);
    }
  };

  if (!booking.data && booking.polling) return <Loading label="Loading booking…" />;
  if (!booking.data) {
    return (
      <div className="page">
        <ErrorMessage error={booking.error ?? 'Booking not found'} onRetry={booking.restart} />
        <Link to="/bookings">← My bookings</Link>
      </div>
    );
  }

  const b = booking.data;
  const p = payment.data;
  const devMode = isDevCheckoutUrl(p?.checkoutUrl);

  return (
    <div className="page narrow">
      <h1>Payment</h1>
      <BookingSummary booking={b} />

      {b.status === 'PENDING_PAYMENT' && (
        <div className="card payment-card">
          <div className="row-between">
            <h3>Pay {formatMoney(b.totalAmount, b.currency)}</h3>
            {b.expiresAt && <Countdown until={b.expiresAt} />}
          </div>

          {!p && payment.polling && <Loading label="Preparing payment…" />}
          {!p && payment.timedOut && (
            <div className="alert alert-warn">
              The payment is not ready yet (payment-service has not received the booking event).
              <button type="button" className="btn btn-small" onClick={payment.restart}>
                Check again
              </button>
            </div>
          )}
          <ErrorMessage error={payment.error} onRetry={payment.restart} />

          {p && p.status === 'PENDING' && !devMode && p.checkoutUrl && (
            <>
              <p className="muted small">You will be sent to Stripe's secure checkout page.</p>
              <button
                type="button"
                className="btn btn-primary btn-block"
                disabled={busy !== null}
                onClick={() => {
                  setBusy('pay');
                  window.location.assign(p.checkoutUrl!);
                }}
              >
                {busy === 'pay' ? 'Redirecting…' : 'Pay with card (Stripe)'}
              </button>
            </>
          )}

          {p && p.status === 'PENDING' && !p.checkoutUrl && (
            <div className="alert alert-warn">The checkout link has expired. Cancel and book again.</div>
          )}

          {p && p.status === 'PENDING' && devMode && (
            <div className="dev-box">
              <p>
                <strong>Dev mode</strong> – payment-service runs with <code>STRIPE_ENABLED=false</code>. Simulate
                the Stripe result:
              </p>
              <div className="btn-row">
                <button type="button" className="btn btn-primary" disabled={busy !== null} onClick={() => run('succeed')}>
                  {busy === 'succeed' ? 'Paying…' : 'Simulate successful payment'}
                </button>
                <button type="button" className="btn" disabled={busy !== null} onClick={() => run('fail')}>
                  {busy === 'fail' ? '…' : 'Simulate failed payment'}
                </button>
              </div>
            </div>
          )}

          {p && p.status !== 'PENDING' && (
            <p>
              Payment <StatusBadge status={p.status} /> – waiting for the booking to update…
            </p>
          )}

          <ErrorMessage error={actionError} />

          <button
            type="button"
            className="btn btn-ghost btn-small"
            disabled={busy !== null}
            onClick={() => {
              if (confirm('Cancel this booking and release the seats?')) void run('cancel');
            }}
          >
            Cancel booking
          </button>
        </div>
      )}

      {b.status === 'CONFIRMED' && (
        <div className="alert alert-ok">
          <strong>Payment received – your booking is confirmed!</strong> Your tickets are being issued and will also
          arrive by e-mail.
          <div className="btn-row">
            <Link className="btn btn-primary" to={`/bookings/${b.id}`}>
              View tickets
            </Link>
          </div>
        </div>
      )}

      {(b.status === 'CANCELLED' || b.status === 'EXPIRED') && (
        <div className="alert alert-error">
          This booking is {humanize(b.status).toLowerCase()}
          {b.cancelReason ? ` (${humanize(b.cancelReason).toLowerCase()})` : ''}. The seats have been released.
          <div className="btn-row">
            <Link className="btn" to={`/showtimes/${b.showtimeId}`}>
              Pick seats again
            </Link>
          </div>
        </div>
      )}
    </div>
  );
}
