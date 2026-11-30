import { useState } from 'react';
import { Link } from 'react-router-dom';
import { paymentApi } from '../../api/endpoints';
import { PAYMENT_STATUSES, type PaymentStatus } from '../../api/types';
import { ErrorMessage } from '../../components/ErrorMessage';
import { Loading } from '../../components/Loading';
import { StatusBadge } from '../../components/StatusBadge';
import { useAsync } from '../../hooks/useAsync';
import { formatDateTime, formatMoney, humanize, shortId } from '../../lib/format';

/** GET /api/payments?status=&limit= (ADMIN) */
export function AdminPaymentsPage() {
  const [status, setStatus] = useState<PaymentStatus | ''>('');
  const list = useAsync((signal) => paymentApi.list(status || undefined, 100, signal), [status]);

  return (
    <div>
      <div className="row-between">
        <h2>Payments</h2>
        <div className="filters">
          <select value={status} onChange={(e) => setStatus(e.target.value as PaymentStatus | '')}>
            <option value="">All statuses</option>
            {PAYMENT_STATUSES.map((s) => (
              <option key={s} value={s}>
                {humanize(s)}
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
                <th>Payment</th>
                <th>Booking</th>
                <th>Amount</th>
                <th>Status</th>
                <th>Receipt</th>
                <th>Created</th>
                <th>Completed</th>
              </tr>
            </thead>
            <tbody>
              {list.data.map((p) => (
                <tr key={p.id}>
                  <td className="mono small">{shortId(p.id)}</td>
                  <td className="mono small">
                    <Link to={`/bookings/${p.bookingId}`}>{shortId(p.bookingId)}</Link>
                  </td>
                  <td>{formatMoney(p.amount, p.currency)}</td>
                  <td>
                    <StatusBadge status={p.status} />
                    {p.failureReason && <div className="muted small">{p.failureReason}</div>}
                  </td>
                  <td className="small">
                    {p.receiptUrl ? (
                      <a href={p.receiptUrl} target="_blank" rel="noreferrer">
                        {p.receiptNumber ?? 'Receipt'}
                      </a>
                    ) : (
                      (p.receiptNumber ?? '–')
                    )}
                  </td>
                  <td>{formatDateTime(p.createdAt)}</td>
                  <td>{formatDateTime(p.completedAt)}</td>
                </tr>
              ))}
            </tbody>
          </table>
          {list.data.length === 0 && <p className="muted">No payments.</p>}
        </div>
      )}
    </div>
  );
}
