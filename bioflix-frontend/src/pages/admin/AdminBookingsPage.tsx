import { useState } from 'react';
import { Link } from 'react-router-dom';
import { bookingApi } from '../../api/endpoints';
import { BOOKING_STATUSES, type BookingStatus } from '../../api/types';
import { ErrorMessage } from '../../components/ErrorMessage';
import { Loading } from '../../components/Loading';
import { StatusBadge } from '../../components/StatusBadge';
import { useAsync } from '../../hooks/useAsync';
import { formatDateTime, formatMoney, humanize, seatLabel, shortId } from '../../lib/format';

/** GET /api/v1/bookings?status=&limit= (ADMIN) */
export function AdminBookingsPage() {
  const [status, setStatus] = useState<BookingStatus | ''>('');
  const [limit, setLimit] = useState(100);
  const list = useAsync((signal) => bookingApi.list(status || undefined, limit, signal), [status, limit]);

  return (
    <div>
      <div className="row-between">
        <h2>Bookings</h2>
        <div className="filters">
          <select value={status} onChange={(e) => setStatus(e.target.value as BookingStatus | '')}>
            <option value="">All statuses</option>
            {BOOKING_STATUSES.map((s) => (
              <option key={s} value={s}>
                {humanize(s)}
              </option>
            ))}
          </select>
          <select value={limit} onChange={(e) => setLimit(Number(e.target.value))}>
            {[50, 100, 250, 500].map((n) => (
              <option key={n} value={n}>
                Latest {n}
              </option>
            ))}
          </select>
          <button type="button" className="btn btn-small" onClick={list.reload}>
            Refresh
          </button>
        </div>
      </div>

      {list.loading && !list.data && <Loading />}
      <ErrorMessage error={list.error} onRetry={list.reload} />

      {list.data && (
        <div className="table-wrap">
          <table className="table">
            <thead>
              <tr>
                <th>Booking</th>
                <th>Movie</th>
                <th>Starts</th>
                <th>Seats</th>
                <th>Amount</th>
                <th>Status</th>
                <th>User</th>
                <th>Created</th>
              </tr>
            </thead>
            <tbody>
              {list.data.map((b) => (
                <tr key={b.id}>
                  <td className="mono small">
                    <Link to={`/bookings/${b.id}`}>{shortId(b.id)}</Link>
                  </td>
                  <td>{b.movieTitle}</td>
                  <td>{formatDateTime(b.startsAt)}</td>
                  <td>{b.seats.map(seatLabel).join(', ')}</td>
                  <td>{formatMoney(b.totalAmount, b.currency)}</td>
                  <td>
                    <StatusBadge status={b.status} />
                    {b.cancelReason && <div className="muted small">{humanize(b.cancelReason)}</div>}
                  </td>
                  <td className="mono small" title={b.userId}>
                    {shortId(b.userId)}
                  </td>
                  <td>{formatDateTime(b.createdAt)}</td>
                </tr>
              ))}
            </tbody>
          </table>
          {list.data.length === 0 && <p className="muted">No bookings.</p>}
        </div>
      )}
    </div>
  );
}
