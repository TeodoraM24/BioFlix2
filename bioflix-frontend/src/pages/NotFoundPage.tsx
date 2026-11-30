import { Link } from 'react-router-dom';

export function NotFoundPage() {
  return (
    <div className="page narrow">
      <h1>Page not found</h1>
      <Link to="/">← Back to movies</Link>
    </div>
  );
}
