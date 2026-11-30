import { useState } from 'react';
import type { Movie } from '../api/types';

/** Poster with a generated fallback (the demo seed data has no posterUrl). */
export function MoviePoster({ movie, className = '' }: { movie: Pick<Movie, 'title' | 'posterUrl'>; className?: string }) {
  const [broken, setBroken] = useState(false);

  if (movie.posterUrl && !broken) {
    return (
      <img
        className={`poster ${className}`}
        src={movie.posterUrl}
        alt={`Poster for ${movie.title}`}
        loading="lazy"
        onError={() => setBroken(true)}
      />
    );
  }

  // Stable hue from the title
  let hash = 0;
  for (const ch of movie.title) hash = (hash * 31 + ch.charCodeAt(0)) | 0;
  const hue = Math.abs(hash) % 360;

  return (
    <div
      className={`poster poster-fallback ${className}`}
      style={{
        background: `linear-gradient(160deg, hsl(${hue} 55% 32%), hsl(${(hue + 50) % 360} 60% 14%))`,
      }}
      aria-label={`Poster for ${movie.title}`}
    >
      <span>{movie.title}</span>
    </div>
  );
}
