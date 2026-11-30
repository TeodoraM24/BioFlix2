import { Link, useParams } from 'react-router-dom';
import { catalogApi } from '../api/endpoints';
import type { Movie, Showtime } from '../api/types';
import { ErrorMessage } from '../components/ErrorMessage';
import { Loading } from '../components/Loading';
import { MoviePoster } from '../components/MoviePoster';
import { StatusBadge } from '../components/StatusBadge';
import { useAsync } from '../hooks/useAsync';
import {
  AGE_RATING_LABEL,
  FORMAT_LABEL,
  dayKey,
  formatDate,
  formatDuration,
  formatLocalDate,
  formatMoney,
  formatTime,
} from '../lib/format';

function MinPrice({ showtime }: { showtime: Showtime }) {
  const prices = Object.values(showtime.prices).filter((p): p is number => typeof p === 'number');
  if (prices.length === 0) return null;
  return <span className="small">from {formatMoney(Math.min(...prices), showtime.currency)}</span>;
}

/** GET /api/v1/movies/slug/{slug} + GET /api/v1/movies/{id}/showtimes (both public) */
export function MovieDetailPage() {
  const { slug = '' } = useParams();

  const data = useAsync(
    async (signal): Promise<{ movie: Movie; showtimes: Showtime[] }> => {
      const movie = await catalogApi.getMovieBySlug(slug, signal);
      const showtimes = await catalogApi.listShowtimesForMovie(movie.id, signal);
      return { movie, showtimes };
    },
    [slug],
  );

  if (data.loading) return <Loading />;
  if (data.error || !data.data) {
    return (
      <div className="page">
        <ErrorMessage error={data.error ?? 'Movie not found'} onRetry={data.reload} />
        <Link to="/">← Back to movies</Link>
      </div>
    );
  }

  const { movie, showtimes } = data.data;
  const now = Date.now();
  const upcoming = showtimes
    .filter((s) => s.status === 'SCHEDULED' && new Date(s.startsAt).getTime() > now)
    .sort((a, b) => a.startsAt.localeCompare(b.startsAt));

  const byDay = new Map<string, Showtime[]>();
  for (const s of upcoming) {
    const key = dayKey(s.startsAt);
    byDay.set(key, [...(byDay.get(key) ?? []), s]);
  }

  return (
    <div className="page">
      <Link to="/" className="back-link">
        ← All movies
      </Link>

      <div className="movie-detail">
        <MoviePoster movie={movie} className="poster-large" />
        <div className="movie-info">
          <h1>{movie.title}</h1>
          <p className="muted">
            {formatDuration(movie.durationMinutes)} · {AGE_RATING_LABEL[movie.ageRating]}
            {movie.originalLanguage ? ` · ${movie.originalLanguage}` : ''}
            {movie.releaseDate ? ` · ${formatLocalDate(movie.releaseDate)}` : ''}
          </p>
          <div className="chips">
            <StatusBadge status={movie.status} />
            {movie.genres?.map((g) => (
              <span key={g} className="chip">
                {g}
              </span>
            ))}
          </div>
          {movie.description && <p className="description">{movie.description}</p>}
        </div>
      </div>

      <section className="section">
        <h2>Showtimes</h2>
        {byDay.size === 0 && <p className="muted">No upcoming showtimes.</p>}
        {[...byDay.entries()].map(([day, list]) => (
          <div key={day} className="showtime-day">
            <h3>{formatDate(list[0].startsAt)}</h3>
            <div className="showtime-list">
              {list.map((s) => (
                <Link key={s.id} to={`/showtimes/${s.id}`} className="showtime-card">
                  <span className="showtime-time">{formatTime(s.startsAt)}</span>
                  <span className="small">
                    {FORMAT_LABEL[s.format]} · {s.language}
                    {s.subtitles ? ` (sub: ${s.subtitles})` : ''}
                  </span>
                  <span className="small muted">
                    {s.cinemaName} · {s.hallName}
                  </span>
                  <MinPrice showtime={s} />
                </Link>
              ))}
            </div>
          </div>
        ))}
      </section>
    </div>
  );
}
