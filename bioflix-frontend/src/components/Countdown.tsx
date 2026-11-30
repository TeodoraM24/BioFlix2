import { useNow } from '../hooks/useNow';
import { formatCountdown } from '../lib/format';

/** Time left on the seat hold (booking.expiresAt, default 15 min). */
export function Countdown({ until, label = 'Seats held for' }: { until: string; label?: string }) {
  const now = useNow(1000);
  const left = new Date(until).getTime() - now;
  return (
    <span className={`countdown ${left < 120_000 ? 'countdown-urgent' : ''}`}>
      {left > 0 ? (
        <>
          {label} <strong>{formatCountdown(left)}</strong>
        </>
      ) : (
        'The seat hold has expired'
      )}
    </span>
  );
}
