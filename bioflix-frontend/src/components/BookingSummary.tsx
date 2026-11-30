import type { Booking } from '../api/types';
import { formatDateTime, formatMoney, seatLabel } from '../lib/format';
import { StatusBadge } from './StatusBadge';

export function BookingSummary({ booking }: { booking: Booking }) {
  return (
    <div className="card booking-summary">
      <div className="row-between">
        <div>
          <h3>{booking.movieTitle}</h3>
          <p className="muted small">
            {formatDateTime(booking.startsAt)} · {booking.hallName}
          </p>
        </div>
        <StatusBadge status={booking.status} />
      </div>
      <div className="chips">
        {booking.seats.map((s) => (
          <span key={seatLabel(s)} className="chip" title={`${s.type.toLowerCase()} · ${formatMoney(s.price, booking.currency)}`}>
            {seatLabel(s)}
          </span>
        ))}
      </div>
      <div className="row-between small">
        <span className="muted">
          {booking.seats.length} seat{booking.seats.length === 1 ? '' : 's'}
        </span>
        <strong>{formatMoney(booking.totalAmount, booking.currency)}</strong>
      </div>
    </div>
  );
}
