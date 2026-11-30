import type { AgeRating, ShowFormat } from '../api/types';
import { config } from '../config';

/** All amounts in the backend are in øre (13500 = 135,00 kr). */
export function formatMoney(ore: number | null | undefined, currency = 'DKK'): string {
  if (ore === null || ore === undefined) return '–';
  return new Intl.NumberFormat(config.locale, { style: 'currency', currency }).format(ore / 100);
}

export function kronerToOre(kr: number): number {
  return Math.round(kr * 100);
}

const dateTimeFmt = new Intl.DateTimeFormat(config.locale, {
  timeZone: config.timeZone,
  weekday: 'short',
  day: 'numeric',
  month: 'short',
  hour: '2-digit',
  minute: '2-digit',
});
const dateFmt = new Intl.DateTimeFormat(config.locale, {
  timeZone: config.timeZone,
  weekday: 'long',
  day: 'numeric',
  month: 'long',
});
const timeFmt = new Intl.DateTimeFormat(config.locale, {
  timeZone: config.timeZone,
  hour: '2-digit',
  minute: '2-digit',
});
const dayKeyFmt = new Intl.DateTimeFormat('en-CA', {
  timeZone: config.timeZone,
  year: 'numeric',
  month: '2-digit',
  day: '2-digit',
});

export const formatDateTime = (iso: string | null | undefined) => (iso ? dateTimeFmt.format(new Date(iso)) : '–');
export const formatDate = (iso: string | null | undefined) => (iso ? dateFmt.format(new Date(iso)) : '–');
export const formatTime = (iso: string | null | undefined) => (iso ? timeFmt.format(new Date(iso)) : '–');
/** YYYY-MM-DD in Copenhagen time – for grouping showtimes by day. */
export const dayKey = (iso: string) => dayKeyFmt.format(new Date(iso));

/** LocalDate ("2026-12-01") – no time zone conversion. */
export function formatLocalDate(date: string | null | undefined): string {
  if (!date) return '–';
  const [y, m, d] = date.split('-').map(Number);
  return new Intl.DateTimeFormat(config.locale, { day: 'numeric', month: 'long', year: 'numeric', timeZone: 'UTC' }).format(
    new Date(Date.UTC(y, m - 1, d)),
  );
}

export function formatDuration(minutes: number): string {
  const h = Math.floor(minutes / 60);
  const m = minutes % 60;
  return h ? `${h} h ${m.toString().padStart(2, '0')} min` : `${m} min`;
}

export function formatCountdown(ms: number): string {
  if (ms <= 0) return '0:00';
  const total = Math.floor(ms / 1000);
  const m = Math.floor(total / 60);
  const s = total % 60;
  return `${m}:${s.toString().padStart(2, '0')}`;
}

export const AGE_RATING_LABEL: Record<AgeRating, string> = {
  A: 'All ages',
  AGE_7: '7+',
  AGE_11: '11+',
  AGE_15: '15+',
};

export const FORMAT_LABEL: Record<ShowFormat, string> = {
  TWO_D: '2D',
  THREE_D: '3D',
  IMAX: 'IMAX',
};

/** "PENDING_PAYMENT" → "Pending payment" */
export function humanize(value: string | null | undefined): string {
  if (!value) return '–';
  const s = value.replace(/_/g, ' ').toLowerCase();
  return s.charAt(0).toUpperCase() + s.slice(1);
}

export function seatLabel(seat: { row: string; number: number }): string {
  return `${seat.row}${seat.number}`;
}

/** Slug like catalog expects: "The Matrix" → "the-matrix" */
export function slugify(text: string): string {
  return text
    .normalize('NFKD')
    .replace(/[̀-ͯ]/g, '')
    .toLowerCase()
    .replace(/æ/g, 'ae')
    .replace(/ø/g, 'oe')
    .replace(/å/g, 'aa')
    .replace(/[^a-z0-9]+/g, '-')
    .replace(/^-+|-+$/g, '');
}

export function shortId(id: string): string {
  return id.length > 8 ? id.slice(0, 8) : id;
}
