import { notificationApi } from '../api/endpoints';
import { ErrorMessage } from '../components/ErrorMessage';
import { Loading } from '../components/Loading';
import { StatusBadge } from '../components/StatusBadge';
import { useAsync } from '../hooks/useAsync';
import { formatDateTime, humanize } from '../lib/format';

/** GET /api/v1/notifications/me – e-mails/SMS the system has sent you */
export function NotificationsPage() {
  const list = useAsync((signal) => notificationApi.mine(signal), []);

  return (
    <div className="page">
      <div className="page-header">
        <h1>Messages</h1>
        <button type="button" className="btn btn-small" onClick={list.reload}>
          Refresh
        </button>
      </div>

      {list.loading && !list.data && <Loading />}
      <ErrorMessage error={list.error} onRetry={list.reload} />
      {list.data?.length === 0 && <p className="muted">No messages yet.</p>}

      {list.data && list.data.length > 0 && (
        <div className="table-wrap">
          <table className="table">
            <thead>
              <tr>
                <th>When</th>
                <th>Type</th>
                <th>Subject</th>
                <th>Sent to</th>
                <th>Status</th>
              </tr>
            </thead>
            <tbody>
              {list.data.map((n) => (
                <tr key={n.id}>
                  <td>{formatDateTime(n.sentAt ?? n.createdAt)}</td>
                  <td>{humanize(n.template)}</td>
                  <td>{n.subject ?? '–'}</td>
                  <td>
                    {n.channel === 'SMS' ? 'SMS ' : ''}
                    {n.recipient}
                  </td>
                  <td>
                    <StatusBadge status={n.status} />
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </div>
  );
}
