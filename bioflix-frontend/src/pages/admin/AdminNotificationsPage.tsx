import { useState } from 'react';
import { notificationApi } from '../../api/endpoints';
import { NOTIFICATION_STATUSES, type NotificationStatus } from '../../api/types';
import { ErrorMessage } from '../../components/ErrorMessage';
import { Loading } from '../../components/Loading';
import { StatusBadge } from '../../components/StatusBadge';
import { useAsync } from '../../hooks/useAsync';
import { formatDateTime, humanize, shortId } from '../../lib/format';

/** GET /api/v1/notifications?status= (ADMIN, latest 100) – "did the customer get their ticket?" */
export function AdminNotificationsPage() {
  const [status, setStatus] = useState<NotificationStatus | ''>('');
  const list = useAsync((signal) => notificationApi.list(status || undefined, signal), [status]);

  return (
    <div>
      <div className="row-between">
        <h2>Notifications</h2>
        <div className="filters">
          <select value={status} onChange={(e) => setStatus(e.target.value as NotificationStatus | '')}>
            <option value="">All statuses</option>
            {NOTIFICATION_STATUSES.map((s) => (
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
                <th>Created</th>
                <th>Template</th>
                <th>Recipient</th>
                <th>Status</th>
                <th>Attempts</th>
                <th>Trigger</th>
                <th>Error</th>
              </tr>
            </thead>
            <tbody>
              {list.data.map((n) => (
                <tr key={n.id}>
                  <td>{formatDateTime(n.createdAt)}</td>
                  <td>{humanize(n.template)}</td>
                  <td>
                    {n.channel} · {n.recipient}
                    <div className="muted small mono" title={n.userId}>
                      user {shortId(n.userId)}
                    </div>
                  </td>
                  <td>
                    <StatusBadge status={n.status} />
                  </td>
                  <td>{n.attempts}</td>
                  <td className="small">{n.triggerEventType ?? '–'}</td>
                  <td className="small">{n.lastError ?? ''}</td>
                </tr>
              ))}
            </tbody>
          </table>
          {list.data.length === 0 && <p className="muted">No notifications.</p>}
        </div>
      )}
    </div>
  );
}
