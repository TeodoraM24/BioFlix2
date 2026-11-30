import { useState } from 'react';
import { Link } from 'react-router-dom';
import { catalogApi } from '../api/endpoints';
import type { MovieStatus } from '../api/types';
import { ErrorMessage } from '../components/ErrorMessage';
import { Loading } from '../components/Loading';
import { MoviePoster } from '../components/MoviePoster';
import { useAsync } from '../hooks/useAsync';
import { AGE_RATING_LABEL, formatDuration, formatLocalDate } from '../lib/format';

const TABS: { status: MovieStatus; label: string }[] = [
  { status: 'NOW_SHOWING', label: 'Now showing' },
  { status: 'COMING_SOON', label: 'Coming soon' },
];

/** GET /api/v1/movies?status=… (public) */
export function MoviesPage() {
  const [status, setStatus] = useState<MovieStatus>('NOW_SHOWING');
  const movies = useAsync((signal) => catalogApi.listMovies(status, signal), [status]);

  return (
    <div className="page">
      <div className="page-header">
        <h1>Movies</h1>
        <div className="tabs">
          {TABS.map((tab) => (
            <button
              key={tab.status}
              type="button"
              className={`tab ${status === tab.status ? 'active' : ''}`}
              onClick={() => setStatus(tab.status)}
            >
              {tab.label}
            </button>
          ))}
        </div>
      </div>

      {movies.loading && <Loading />}
      <ErrorMessage error={movies.error} onRetry={movies.reload} />

      {!movies.loading && movies.data?.length === 0 && <p className="muted">No movies here yet.</p>}

      <div className="movie-grid">
        {movies.data?.map((movie) => (
          <Link key={movie.id} to={`/movies/${movie.slug}`} className="movie-card">
            <MoviePoster movie={movie} />
            <div className="movie-card-body">
              <h3>{movie.title}</h3>
              <p className="muted small">
                {formatDuration(movie.durationMinutes)} · {AGE_RATING_LABEL[movie.ageRating]}
                {movie.genres?.length ? ` · ${movie.genres.join(', ')}` : ''}
              </p>
              {movie.status === 'COMING_SOON' && movie.releaseDate && (
                <p className="small">Premiere {formatLocalDate(movie.releaseDate)}</p>
              )}
            </div>
          </Link>
        ))}
      </div>
    </div>
  );
}
