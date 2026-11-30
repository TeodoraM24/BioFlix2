import { useState } from 'react';
import { userApi } from '../../api/endpoints';
import type { Role, UserResponse } from '../../api/types';
import { useAuth } from '../../auth/AuthContext';
import { ErrorMessage } from '../../components/ErrorMessage';
import { Loading } from '../../components/Loading';
import { useAsync } from '../../hooks/useAsync';
import { formatDateTime } from '../../lib/format';

/** GET /api/v1/users, PUT /api/v1/users/{id}/role, DELETE /api/v1/users/{id} (ADMIN) */
export function AdminUsersPage() {
  const { user: me } = useAuth();
  const users = useAsync((signal) => userApi.list(signal), []);
  const [error, setError] = useState<unknown>(null);
  const [filter, setFilter] = useState('');

  const changeRole = async (u: UserResponse, role: Role) => {
    setError(null);
    try {
      await userApi.changeRole(u.id, role);
      users.reload();
    } catch (e) {
      setError(e);
    }
  };

  const remove = async (u: UserResponse) => {
    if (!confirm(`Delete ${u.email}? Their personal data is anonymised.`)) return;
    setError(null);
    try {
      await userApi.delete(u.id);
      users.reload();
    } catch (e) {
      setError(e);
    }
  };

  const q = filter.trim().toLowerCase();
  const shown = (users.data ?? []).filter(
    (u) => !q || u.email.toLowerCase().includes(q) || u.fullName.toLowerCase().includes(q),
  );

  return (
    <div>
      <div className="row-between">
        <h2>Users</h2>
        <input className="search" placeholder="Search name or e-mail" value={filter} onChange={(e) => setFilter(e.target.value)} />
      </div>

      <ErrorMessage error={error} />
      {users.loading && !users.data && <Loading />}
      <ErrorMessage error={users.error} onRetry={users.reload} />

      {users.data && (
        <div className="table-wrap">
          <table className="table">
            <thead>
              <tr>
                <th>Name</th>
                <th>E-mail</th>
                <th>Phone</th>
                <th>Role</th>
                <th>Created</th>
                <th />
              </tr>
            </thead>
            <tbody>
              {shown.map((u) => (
                <tr key={u.id}>
                  <td>{u.fullName}</td>
                  <td>{u.email}</td>
                  <td>
                    {u.phone ?? '–'}
                    {u.smsOptIn && <span className="muted small"> · SMS</span>}
                  </td>
                  <td>
                    <select
                      value={u.role}
                      // An admin cannot remove their own ADMIN role (user-service answers 403)
                      disabled={u.id === me?.id}
                      onChange={(e) => changeRole(u, e.target.value as Role)}
                    >
                      <option value="CUSTOMER">Customer</option>
                      <option value="ADMIN">Admin</option>
                    </select>
                  </td>
                  <td>{formatDateTime(u.createdAt)}</td>
                  <td className="actions">
                    {u.id !== me?.id && (
                      <button type="button" className="btn btn-small btn-danger" onClick={() => remove(u)}>
                        Delete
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
