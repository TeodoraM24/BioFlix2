import { Link } from 'react-router-dom';
import { ticketApi } from '../api/endpoints';
import { ErrorMessage } from '../components/ErrorMessage';
import { Loading } from '../components/Loading';
import { TicketCard } from '../components/TicketCard';
import { useAsync } from '../hooks/useAsync';

/** GET /api/v1/tickets/me */
export function MyTicketsPage() {
  const tickets = useAsync((signal) => ticketApi.mine(signal), []);
  const now = Date.now();
  const sorted = [...(tickets.data ?? [])].sort((a, b) => a.startsAt.localeCompare(b.startsAt));
  const upcoming = sorted.filter((t) => t.status === 'VALID' && new Date(t.startsAt).getTime() > now - 3 * 3600_000);
  const other = sorted.filter((t) => !upcoming.includes(t)).reverse();

  return (
    <div className="page">
      <div className="page-header">
        <h1>My tickets</h1>
        <button type="button" className="btn btn-small" onClick={tickets.reload}>
          Refresh
        </button>
      </div>

      {tickets.loading && !tickets.data && <Loading />}
      <ErrorMessage error={tickets.error} onRetry={tickets.reload} />

      {tickets.data?.length === 0 && (
        <p className="muted">
          No tickets yet – tickets are issued when a booking is paid. <Link to="/">Find a movie</Link>
        </p>
      )}

      {upcoming.length > 0 && (
        <section className="section">
          <h2>Upcoming</h2>
          <p className="muted small">Show the QR code at the entrance.</p>
          <div className="ticket-list">
            {upcoming.map((t) => (
              <TicketCard key={t.id} ticket={t} />
            ))}
          </div>
        </section>
      )}

      {other.length > 0 && (
        <section className="section">
          <h2>Used, void and past</h2>
          <div className="ticket-list">
            {other.map((t) => (
              <TicketCard key={t.id} ticket={t} />
            ))}
          </div>
        </section>
      )}
    </div>
  );
}
