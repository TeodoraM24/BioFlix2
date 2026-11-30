import { useState, type FormEvent } from 'react';
import { catalogApi } from '../../api/endpoints';
import { AGE_RATINGS, MOVIE_STATUSES, type Movie, type MovieRequest } from '../../api/types';
import { ErrorMessage } from '../../components/ErrorMessage';
import { Loading } from '../../components/Loading';
import { StatusBadge } from '../../components/StatusBadge';
import { useAsync } from '../../hooks/useAsync';
import { AGE_RATING_LABEL, formatDuration, formatLocalDate, humanize, slugify } from '../../lib/format';

const EMPTY: MovieRequest = {
  title: '',
  slug: '',
  description: '',
  durationMinutes: 120,
  ageRating: 'A',
  genres: [],
  originalLanguage: '',
  releaseDate: '',
  posterUrl: '',
  status: 'COMING_SOON',
};

function toRequest(m: Movie): MovieRequest {
  return {
    title: m.title,
    slug: m.slug,
    description: m.description ?? '',
    durationMinutes: m.durationMinutes,
    ageRating: m.ageRating,
    genres: m.genres ?? [],
    originalLanguage: m.originalLanguage ?? '',
    releaseDate: m.releaseDate ?? '',
    posterUrl: m.posterUrl ?? '',
    status: m.status,
  };
}

/** POST/PUT/DELETE /api/v1/movies (ADMIN) */
export function AdminMoviesPage() {
  const movies = useAsync((signal) => catalogApi.listMovies(undefined, signal), []);
  const [editing, setEditing] = useState<{ id: string | null; form: MovieRequest } | null>(null);
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);

  const remove = async (m: Movie) => {
    if (!confirm(`Delete "${m.title}"?`)) return;
    setError(null);
    try {
      await catalogApi.deleteMovie(m.id);
      movies.reload();
    } catch (e) {
      setError(e);
    }
  };

  const save = async (e: FormEvent) => {
    e.preventDefault();
    if (!editing) return;
    setBusy(true);
    setError(null);
    const f = editing.form;
    const body: MovieRequest = {
      ...f,
      description: f.description || null,
      originalLanguage: f.originalLanguage || null,
      releaseDate: f.releaseDate || null,
      posterUrl: f.posterUrl || null,
    };
    try {
      if (editing.id) await catalogApi.updateMovie(editing.id, body);
      else await catalogApi.createMovie(body);
      setEditing(null);
      movies.reload();
    } catch (err) {
      setError(err);
    } finally {
      setBusy(false);
    }
  };

  const set = <K extends keyof MovieRequest>(key: K, value: MovieRequest[K]) =>
    setEditing((prev) => (prev ? { ...prev, form: { ...prev.form, [key]: value } } : prev));

  return (
    <div>
      <div className="row-between">
        <h2>Movies</h2>
        <button type="button" className="btn btn-primary btn-small" onClick={() => setEditing({ id: null, form: EMPTY })}>
          + New movie
        </button>
      </div>

      <ErrorMessage error={error} />

      {editing && (
        <form className="card form" onSubmit={save}>
          <h3>{editing.id ? 'Edit movie' : 'New movie'}</h3>
          <div className="grid-2">
            <label>
              Title
              <input
                value={editing.form.title}
                required
                onChange={(e) => {
                  const title = e.target.value;
                  setEditing((prev) =>
                    prev
                      ? {
                          ...prev,
                          form: {
                            ...prev.form,
                            title,
                            // Auto-slug for new movies until the slug is edited by hand
                            slug: !prev.id && prev.form.slug === slugify(prev.form.title) ? slugify(title) : prev.form.slug,
                          },
                        }
                      : prev,
                  );
                }}
              />
            </label>
            <label>
              Slug (unique)
              <input value={editing.form.slug} required onChange={(e) => set('slug', e.target.value)} />
            </label>
            <label>
              Duration (minutes)
              <input
                type="number"
                min={1}
                value={editing.form.durationMinutes}
                required
                onChange={(e) => set('durationMinutes', Number(e.target.value))}
              />
            </label>
            <label>
              Age rating
              <select value={editing.form.ageRating} onChange={(e) => set('ageRating', e.target.value as MovieRequest['ageRating'])}>
                {AGE_RATINGS.map((a) => (
                  <option key={a} value={a}>
                    {AGE_RATING_LABEL[a]}
                  </option>
                ))}
              </select>
            </label>
            <label>
              Status
              <select value={editing.form.status} onChange={(e) => set('status', e.target.value as MovieRequest['status'])}>
                {MOVIE_STATUSES.map((s) => (
                  <option key={s} value={s}>
                    {humanize(s)}
                  </option>
                ))}
              </select>
            </label>
            <label>
              Release date
              <input type="date" value={editing.form.releaseDate ?? ''} onChange={(e) => set('releaseDate', e.target.value)} />
            </label>
            <label>
              Genres (comma separated)
              <input
                value={(editing.form.genres ?? []).join(', ')}
                onChange={(e) =>
                  set(
                    'genres',
                    e.target.value.split(',').map((g) => g.trim()).filter(Boolean),
                  )
                }
              />
            </label>
            <label>
              Original language
              <input value={editing.form.originalLanguage ?? ''} onChange={(e) => set('originalLanguage', e.target.value)} />
            </label>
          </div>
          <label>
            Poster URL
            <input type="url" value={editing.form.posterUrl ?? ''} onChange={(e) => set('posterUrl', e.target.value)} />
          </label>
          <label>
            Description
            <textarea rows={4} value={editing.form.description ?? ''} onChange={(e) => set('description', e.target.value)} />
          </label>
          <div className="btn-row">
            <button type="submit" className="btn btn-primary" disabled={busy}>
              {busy ? 'Saving…' : 'Save'}
            </button>
            <button type="button" className="btn" onClick={() => setEditing(null)}>
              Cancel
            </button>
          </div>
        </form>
      )}

      {movies.loading && !movies.data && <Loading />}
      <ErrorMessage error={movies.error} onRetry={movies.reload} />

      {movies.data && (
        <div className="table-wrap">
          <table className="table">
            <thead>
              <tr>
                <th>Title</th>
                <th>Status</th>
                <th>Length</th>
                <th>Rating</th>
                <th>Release</th>
                <th />
              </tr>
            </thead>
            <tbody>
              {movies.data.map((m) => (
                <tr key={m.id}>
                  <td>
                    <strong>{m.title}</strong>
                    <div className="muted small mono">{m.slug}</div>
                  </td>
                  <td>
                    <StatusBadge status={m.status} />
                  </td>
                  <td>{formatDuration(m.durationMinutes)}</td>
                  <td>{AGE_RATING_LABEL[m.ageRating]}</td>
                  <td>{formatLocalDate(m.releaseDate)}</td>
                  <td className="actions">
                    <button type="button" className="btn btn-small" onClick={() => setEditing({ id: m.id, form: toRequest(m) })}>
                      Edit
                    </button>
                    <button type="button" className="btn btn-small btn-danger" onClick={() => remove(m)}>
                      Delete
                    </button>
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
