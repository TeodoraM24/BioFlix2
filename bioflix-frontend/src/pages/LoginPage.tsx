import { useEffect, useState, type FormEvent } from 'react';
import { Navigate, useLocation, useNavigate } from 'react-router-dom';
import { useAuth } from '../auth/AuthContext';
import { ErrorMessage } from '../components/ErrorMessage';
import { Loading } from '../components/Loading';
import { slugify } from '../lib/format';

const PRESETS = [
  { label: 'Anna (customer)', sub: 'auth0|anna', email: 'anna@example.com', name: 'Anna Hansen' },
  { label: 'Bo (customer)', sub: 'auth0|bo', email: 'bo@example.com', name: 'Bo Jensen' },
  // user-service makes ADMIN_EMAILS (default admin@bioflix.local) an ADMIN on first login
  { label: 'Admin', sub: 'auth0|admin', email: 'admin@bioflix.local', name: 'Admin' },
];

export function LoginPage() {
  const { mode, isAuthenticated, isLoading, login } = useAuth();
  const location = useLocation();
  const navigate = useNavigate();
  const from = (location.state as { from?: string } | null)?.from ?? '/';

  const [email, setEmail] = useState('');
  const [name, setName] = useState('');
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);

  // Auth0: go straight to the hosted login page
  useEffect(() => {
    if (mode === 'auth0' && !isAuthenticated && !isLoading) void login({ returnTo: from });
  }, [mode, isAuthenticated, isLoading, login, from]);

  if (isAuthenticated && !isLoading) return <Navigate to={from} replace />;
  if (mode === 'auth0') return <Loading label="Redirecting to login…" />;

  const devLogin = async (sub: string, mail: string, fullName: string) => {
    setBusy(true);
    setError(null);
    try {
      await login({ dev: { sub, email: mail, name: fullName || undefined } });
      navigate(from, { replace: true });
    } catch (e) {
      setError(e);
    } finally {
      setBusy(false);
    }
  };

  const submit = (e: FormEvent) => {
    e.preventDefault();
    const mail = email.trim();
    // A stable "sub" per e-mail, like an Auth0 user id
    void devLogin(`dev|${slugify(mail)}`, mail, name.trim());
  };

  return (
    <div className="page narrow">
      <h1>Log in</h1>
      <div className="alert alert-warn small">
        <strong>Dev login.</strong> user-service runs with the <code>dev</code> profile and issues test tokens
        (<code>POST /api/v1/dev/token</code>). Use <code>admin@bioflix.local</code> for an admin account.
      </div>

      <div className="card">
        <h3>Quick login</h3>
        <div className="btn-row">
          {PRESETS.map((p) => (
            <button
              key={p.sub}
              type="button"
              className="btn"
              disabled={busy}
              onClick={() => devLogin(p.sub, p.email, p.name)}
            >
              {p.label}
            </button>
          ))}
        </div>
      </div>

      <form className="card form" onSubmit={submit}>
        <h3>Or any e-mail</h3>
        <label>
          E-mail
          <input type="email" value={email} onChange={(e) => setEmail(e.target.value)} required />
        </label>
        <label>
          Name
          <input value={name} onChange={(e) => setName(e.target.value)} placeholder="Defaults to the e-mail" />
        </label>
        <ErrorMessage error={error} />
        <button type="submit" className="btn btn-primary" disabled={busy}>
          {busy ? 'Logging in…' : 'Log in'}
        </button>
      </form>
    </div>
  );
}
