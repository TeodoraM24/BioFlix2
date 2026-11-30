import type { Ticket } from '../api/types';
import { formatDateTime, seatLabel } from '../lib/format';
import { QrImage } from './QrImage';
import { StatusBadge } from './StatusBadge';

export function TicketCard({ ticket, showMovie = true }: { ticket: Ticket; showMovie?: boolean }) {
  return (
    <div className={`ticket ticket-${ticket.status.toLowerCase()}`}>
      <div className="ticket-info">
        {showMovie && <h3>{ticket.movieTitle}</h3>}
        <p className="muted small">
          {formatDateTime(ticket.startsAt)} · {ticket.hallName}
        </p>
        <p className="ticket-seat">
          Seat <strong>{seatLabel(ticket.seat)}</strong>
          {ticket.seat.type !== 'STANDARD' && <span className="muted"> · {ticket.seat.type.toLowerCase()}</span>}
        </p>
        <p className="small mono">{ticket.ticketNumber}</p>
        <StatusBadge status={ticket.status} />
        {ticket.status === 'SCANNED' && ticket.scannedAt && (
          <p className="muted small">Scanned {formatDateTime(ticket.scannedAt)}</p>
        )}
      </div>
      {ticket.status === 'VALID' ? (
        <QrImage qrUrl={ticket.qrUrl} alt={`QR code for ticket ${ticket.ticketNumber}`} />
      ) : (
        <div className="qr qr-missing">{ticket.status === 'VOID' ? 'Void' : 'Used'}</div>
      )}
    </div>
  );
}
