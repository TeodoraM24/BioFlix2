import { Link } from 'react-router-dom';
import { bookingApi } from '../api/endpoints';
import { ErrorMessage } from '../components/ErrorMessage';
import { Loading } from '../components/Loading';
import { StatusBadge } from '../components/StatusBadge';
import { Countdown } from '../components/Countdown';
import { useAsync } from '../hooks/useAsync';
import { formatDateTime, formatMoney, seatLabel } from '../lib/format';

/** GET /api/v1/bookings/me – newest first */
export function MyBookingsPage() {
  const bookings = useAsync((signal) => bookingApi.mine(signal), []);

  return (
    <div className="page">
      <div className="page-header">
        <h1>My bookings</h1>
        <button type="button" className="btn btn-small" onClick={bookings.reload}>
          Refresh
        </button>
      </div>

      {bookings.loading && !bookings.data && <Loading />}
      <ErrorMessage error={bookings.error} onRetry={bookings.reload} />

      {bookings.data?.length === 0 && (
        <p className="muted">
          No bookings yet. <Link to="/">Find a movie</Link>
        </p>
      )}

      <div className="list">
        {bookings.data?.map((b) => (
          <div key={b.id} className="card list-item">
            <div className="list-main">
              <Link to={`/bookings/${b.id}`} className="list-title">
                {b.movieTitle}
              </Link>
              <p className="muted small">
                {formatDateTime(b.startsAt)} · {b.hallName} · seats {b.seats.map(seatLabel).join(', ')}
              </p>
              {b.status === 'PENDING_PAYMENT' && b.expiresAt && <Countdown until={b.expiresAt} />}
            </div>
            <div className="list-side">
              <StatusBadge status={b.status} />
              <strong>{formatMoney(b.totalAmount, b.currency)}</strong>
              {b.status === 'PENDING_PAYMENT' ? (
                <Link className="btn btn-primary btn-small" to={`/bookings/${b.id}/pay`}>
                  Pay now
                </Link>
              ) : (
                <Link className="btn btn-small" to={`/bookings/${b.id}`}>
                  Details
                </Link>
              )}
            </div>
          </div>
        ))}
      </div>
    </div>
  );
}
