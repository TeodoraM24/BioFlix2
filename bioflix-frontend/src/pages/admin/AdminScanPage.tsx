import { useState, type FormEvent } from 'react';
import { ticketApi } from '../../api/endpoints';
import type { Ticket } from '../../api/types';
import { ErrorMessage } from '../../components/ErrorMessage';
import { StatusBadge } from '../../components/StatusBadge';
import { formatDateTime, seatLabel } from '../../lib/format';

/**
 * Door scanner: POST /api/v1/tickets/scan { qrToken, showtimeId? } (ADMIN).
 * A hardware QR scanner usually acts as a keyboard – focus the field, scan, and it submits on Enter.
 * Optional showtimeId rejects tickets for another showtime.
 */
export function AdminScanPage() {
  const [qrToken, setQrToken] = useState('');
  const [showtimeId, setShowtimeId] = useState('');
  const [result, setResult] = useState<Ticket | null>(null);
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);

  const scan = async (e: FormEvent) => {
    e.preventDefault();
    setBusy(true);
    setError(null);
    setResult(null);
    try {
      const ticket = await ticketApi.scan({ qrToken: qrToken.trim(), showtimeId: showtimeId.trim() || undefined });
      setResult(ticket);
      setQrToken('');
    } catch (err) {
      setError(err);
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="narrow">
      <h2>Scan tickets</h2>
      <form className="card form" onSubmit={scan}>
        <label>
          QR token
          <input value={qrToken} onChange={(e) => setQrToken(e.target.value)} autoFocus required placeholder="Scan or paste the QR content" />
        </label>
        <label>
          Showtime id (optional)
          <input value={showtimeId} onChange={(e) => setShowtimeId(e.target.value)} placeholder="Only accept tickets for this showtime" />
        </label>
        <button type="submit" className="btn btn-primary" disabled={busy}>
          {busy ? 'Checking…' : 'Check ticket'}
        </button>
      </form>

      {error != null && (
        <div className="scan-result scan-bad">
          <strong>✗ Not admitted</strong>
          <ErrorMessage error={error} />
        </div>
      )}
      {result && (
        <div className="scan-result scan-ok">
          <strong>✓ Admitted</strong>
          <p>
            {result.movieTitle} · {formatDateTime(result.startsAt)} · {result.hallName}
          </p>
          <p>
            Seat <strong>{seatLabel(result.seat)}</strong> ({result.seat.type.toLowerCase()}) · {result.ticketNumber}{' '}
            <StatusBadge status={result.status} />
          </p>
        </div>
      )}
    </div>
  );
}
