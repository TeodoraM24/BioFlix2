import { humanize } from '../lib/format';

const TONE: Record<string, 'ok' | 'warn' | 'bad' | 'muted' | 'info'> = {
  // booking
  CONFIRMED: 'ok',
  PENDING_PAYMENT: 'warn',
  CANCELLED: 'bad',
  EXPIRED: 'muted',
  // payment
  COMPLETED: 'ok',
  PENDING: 'warn',
  FAILED: 'bad',
  REFUNDED: 'info',
  // ticket
  VALID: 'ok',
  SCANNED: 'info',
  VOID: 'muted',
  // notification
  SENT: 'ok',
  QUEUED: 'warn',
  DISPATCHED: 'info',
  // catalog
  NOW_SHOWING: 'ok',
  COMING_SOON: 'info',
  ARCHIVED: 'muted',
  SCHEDULED: 'ok',
  // user
  ADMIN: 'info',
  CUSTOMER: 'muted',
};

export function StatusBadge({ status }: { status: string | null | undefined }) {
  if (!status) return null;
  return <span className={`badge badge-${TONE[status] ?? 'muted'}`}>{humanize(status)}</span>;
}
