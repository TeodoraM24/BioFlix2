import { useEffect, useState, type FormEvent } from 'react';
import { Link } from 'react-router-dom';
import { catalogApi } from '../../api/endpoints';
import { SEAT_TYPES, SHOW_FORMATS, type SeatType, type ShowFormat, type ShowtimeRequest } from '../../api/types';
import { ErrorMessage } from '../../components/ErrorMessage';
import { Loading } from '../../components/Loading';
import { StatusBadge } from '../../components/StatusBadge';
import { useAsync } from '../../hooks/useAsync';
import { FORMAT_LABEL, formatDateTime, formatMoney, kronerToOre } from '../../lib/format';

/**
 * Catalog has no "list all showtimes" endpoint, only GET /api/v1/movies/{id}/showtimes – so pick a movie first.
 * POST /api/v1/showtimes, POST /api/v1/showtimes/{id}/cancel (ADMIN).
 * Prices are sent in øre per seat type; the form takes kroner.
 */
export function AdminShowtimesPage() {
  const movies = useAsync((signal) => catalogApi.listMovies(undefined, signal), []);
  const halls = useAsync((signal) => catalogApi.listHalls(undefined, signal), []);
  const [movieId, setMovieId] = useState('');

  useEffect(() => {
    if (!movieId && movies.data?.length) setMovieId(movies.data[0].id);
  }, [movies.data, movieId]);

  const showtimes = useAsync(
    async (signal) => (movieId ? catalogApi.listShowtimesForMovie(movieId, signal) : []),
    [movieId],
  );

  // ---- create form
  const [hallId, setHallId] = useState('');
  const [startsAt, setStartsAt] = useState('');
  const [format, setFormat] = useState<ShowFormat>('TWO_D');
  const [language, setLanguage] = useState('English');
  const [subtitles, setSubtitles] = useState('Danish');
  const [prices, setPrices] = useState<Record<SeatType, string>>({ STANDARD: '135', VIP: '175', WHEELCHAIR: '135' });
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    if (!hallId && halls.data?.length) setHallId(halls.data[0].id);
  }, [halls.data, hallId]);

  // Only offer prices for seat types that exist in the selected hall
  const hall = halls.data?.find((h) => h.id === hallId);
  const hallSeatTypes = hall
    ? SEAT_TYPES.filter((t) => hall.rows.some((r) => r.seats.some((s) => s.type === t)))
    : SEAT_TYPES;

  const create = async (e: FormEvent) => {
    e.preventDefault();
    setBusy(true);
    setError(null);
    const priceMap: ShowtimeRequest['prices'] = {};
    for (const t of hallSeatTypes) {
      const kr = Number(prices[t]);
      if (prices[t] !== '' && !Number.isNaN(kr)) priceMap[t] = kronerToOre(kr);
    }
    try {
      await catalogApi.createShowtime({
        movieId,
        hallId,
        // datetime-local is in the browser's time zone → convert to a UTC instant
        startsAt: new Date(startsAt).toISOString(),
        format,
        language: language.trim(),
        subtitles: subtitles.trim() || null,
        prices: priceMap,
      });
      setStartsAt('');
      showtimes.reload();
    } catch (err) {
      setError(err);
    } finally {
      setBusy(false);
    }
  };

  const cancel = async (id: string) => {
    if (!confirm('Cancel this showtime?')) return;
    setError(null);
    try {
      await catalogApi.cancelShowtime(id);
      showtimes.reload();
    } catch (err) {
      setError(err);
    }
  };

  if (movies.loading && !movies.data) return <Loading />;

  return (
    <div>
      <h2>Showtimes</h2>
      <ErrorMessage error={movies.error ?? halls.error} />

      <label className="inline-label">
        Movie
        <select value={movieId} onChange={(e) => setMovieId(e.target.value)}>
          {movies.data?.map((m) => (
            <option key={m.id} value={m.id}>
              {m.title}
            </option>
          ))}
        </select>
      </label>

      <form className="card form" onSubmit={create}>
        <h3>New showtime</h3>
        <div className="grid-3">
          <label>
            Hall
            <select value={hallId} onChange={(e) => setHallId(e.target.value)} required>
              {halls.data?.map((h) => (
                <option key={h.id} value={h.id}>
                  {h.cinemaName} · {h.name} ({h.capacity} seats)
                </option>
              ))}
            </select>
          </label>
          <label>
            Starts (local time)
            <input type="datetime-local" value={startsAt} onChange={(e) => setStartsAt(e.target.value)} required />
          </label>
          <label>
            Format
            <select value={format} onChange={(e) => setFormat(e.target.value as ShowFormat)}>
              {SHOW_FORMATS.map((f) => (
                <option key={f} value={f}>
                  {FORMAT_LABEL[f]}
                </option>
              ))}
            </select>
          </label>
          <label>
            Language
            <input value={language} onChange={(e) => setLanguage(e.target.value)} required />
          </label>
          <label>
            Subtitles
            <input value={subtitles} onChange={(e) => setSubtitles(e.target.value)} />
          </label>
        </div>
        <div className="grid-3">
          {hallSeatTypes.map((t) => (
            <label key={t}>
              Price {t.toLowerCase()} (kr)
              <input
                type="number"
                min={1}
                step="0.01"
                value={prices[t]}
                onChange={(e) => setPrices((p) => ({ ...p, [t]: e.target.value }))}
                required
              />
            </label>
          ))}
        </div>
        <ErrorMessage error={error} />
        <button type="submit" className="btn btn-primary" disabled={busy || !movieId || !hallId}>
          {busy ? 'Creating…' : 'Create showtime'}
        </button>
      </form>

      {showtimes.loading && !showtimes.data && <Loading />}
      <ErrorMessage error={showtimes.error} onRetry={showtimes.reload} />
      {showtimes.data && showtimes.data.length === 0 && <p className="muted">No showtimes for this movie.</p>}
      {showtimes.data && showtimes.data.length > 0 && (
        <div className="table-wrap">
          <table className="table">
            <thead>
              <tr>
                <th>Starts</th>
                <th>Hall</th>
                <th>Format</th>
                <th>Prices</th>
                <th>Status</th>
                <th />
              </tr>
            </thead>
            <tbody>
              {[...showtimes.data]
                .sort((a, b) => a.startsAt.localeCompare(b.startsAt))
                .map((s) => (
                  <tr key={s.id}>
                    <td>{formatDateTime(s.startsAt)}</td>
                    <td>
                      {s.cinemaName} · {s.hallName}
                    </td>
                    <td>
                      {FORMAT_LABEL[s.format]} · {s.language}
                      {s.subtitles ? ` / ${s.subtitles}` : ''}
                    </td>
                    <td className="small">
                      {Object.entries(s.prices)
                        .map(([t, p]) => `${t.toLowerCase()} ${formatMoney(p, s.currency)}`)
                        .join(', ')}
                    </td>
                    <td>
                      <StatusBadge status={s.status} />
                    </td>
                    <td className="actions">
                      <Link className="btn btn-small" to={`/showtimes/${s.id}`}>
                        Seats
                      </Link>
                      {s.status === 'SCHEDULED' && (
                        <button type="button" className="btn btn-small btn-danger" onClick={() => cancel(s.id)}>
                          Cancel
                        </button>
                      )}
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
