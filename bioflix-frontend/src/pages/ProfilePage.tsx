import { useEffect, useState, type FormEvent } from 'react';
import { useNavigate } from 'react-router-dom';
import { userApi } from '../api/endpoints';
import { useAuth } from '../auth/AuthContext';
import { ErrorMessage } from '../components/ErrorMessage';
import { Loading } from '../components/Loading';
import { StatusBadge } from '../components/StatusBadge';
import { formatDateTime } from '../lib/format';

/**
 * GET/PUT/DELETE /api/v1/users/me
 * PUT body: { email, fullName, phone, smsOptIn } – smsOptIn=true requires a phone (user-service validates).
 * Changes publish user.updated so notification-service uses the new e-mail/phone.
 */
export function ProfilePage() {
  const { user, refreshUser, logout, profileError } = useAuth();
  const navigate = useNavigate();

  const [email, setEmail] = useState('');
  const [fullName, setFullName] = useState('');
  const [phone, setPhone] = useState('');
  const [smsOptIn, setSmsOptIn] = useState(false);
  const [saving, setSaving] = useState(false);
  const [saved, setSaved] = useState(false);
  const [error, setError] = useState<unknown>(null);

  useEffect(() => {
    if (!user) return;
    setEmail(user.email);
    setFullName(user.fullName);
    setPhone(user.phone ?? '');
    setSmsOptIn(user.smsOptIn);
  }, [user]);

  if (!user) {
    return profileError ? (
      <div className="page narrow">
        <ErrorMessage error={profileError} onRetry={refreshUser} />
      </div>
    ) : (
      <Loading />
    );
  }

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setSaving(true);
    setSaved(false);
    setError(null);
    try {
      await userApi.updateMe({
        email: email.trim(),
        fullName: fullName.trim(),
        phone: phone.trim() || null,
        smsOptIn,
      });
      await refreshUser();
      setSaved(true);
    } catch (err) {
      setError(err);
    } finally {
      setSaving(false);
    }
  };

  const deleteAccount = async () => {
    if (!confirm('Delete your account? Your personal data is anonymised and this cannot be undone.')) return;
    try {
      await userApi.deleteMe();
      logout();
      navigate('/');
    } catch (err) {
      setError(err);
    }
  };

  return (
    <div className="page narrow">
      <h1>Profile</h1>
      <p className="muted small">
        <StatusBadge status={user.role} /> Member since {formatDateTime(user.createdAt)}
      </p>

      <form className="card form" onSubmit={submit}>
        <label>
          Full name
          <input value={fullName} onChange={(e) => setFullName(e.target.value)} required maxLength={200} />
        </label>
        <label>
          E-mail
          <input type="email" value={email} onChange={(e) => setEmail(e.target.value)} required maxLength={320} />
        </label>
        <label>
          Phone
          <input
            type="tel"
            value={phone}
            onChange={(e) => setPhone(e.target.value)}
            placeholder="+4512345678"
            pattern="^\+?[0-9 ]{8,15}$"
          />
        </label>
        <label className="checkbox">
          <input type="checkbox" checked={smsOptIn} onChange={(e) => setSmsOptIn(e.target.checked)} />
          Send me SMS notifications (requires a phone number)
        </label>

        <ErrorMessage error={error} />
        {saved && <div className="alert alert-ok">Saved.</div>}

        <div className="btn-row">
          <button type="submit" className="btn btn-primary" disabled={saving}>
            {saving ? 'Saving…' : 'Save'}
          </button>
        </div>
      </form>

      <section className="section danger-zone">
        <h2>Delete account</h2>
        <p className="muted small">
          Your bookings stay in the system, but your name, e-mail and phone are removed. You will not be able to log
          in with this account again.
        </p>
        <button type="button" className="btn btn-danger" onClick={deleteAccount}>
          Delete my account
        </button>
      </section>
    </div>
  );
}
