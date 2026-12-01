import { E2E_PORTS } from './stack';

/** Small client for the admin API, used to create the test data (not by the tests themselves). */

export const gateway = `http://localhost:${E2E_PORTS.gateway}`;

/** Same sub and e-mail as the frontend's "Admin" quick login, so both are the same user (ADMIN_EMAILS). */
export async function adminToken(): Promise<string> {
  const response = await fetch(`${gateway}/api/v1/dev/token`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ sub: 'auth0|admin', email: 'admin@bioflix.local', name: 'Admin' }),
  });
  const { access_token: token } = (await response.json()) as { access_token: string };
  const me = await api<{ role: string }>('GET', '/api/v1/users/me', token);
  if (me.role !== 'ADMIN') {
    throw new Error('admin@bioflix.local is not ADMIN – user-service must run with ADMIN_EMAILS=admin@bioflix.local');
  }
  return token;
}

export async function api<T>(method: string, path: string, token?: string, body?: unknown): Promise<T> {
  const response = await fetch(`${gateway}${path}`, {
    method,
    headers: {
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
      ...(body !== undefined ? { 'Content-Type': 'application/json' } : {}),
    },
    body: body !== undefined ? JSON.stringify(body) : undefined,
  });
  if (!response.ok) {
    throw new Error(`${method} ${path} failed with ${response.status}: ${await response.text()}`);
  }
  return (response.status === 204 ? undefined : await response.json()) as T;
}

export async function until(check: () => Promise<boolean>, what: string, timeoutMs = 60_000) {
  const deadline = Date.now() + timeoutMs;
  let lastError: unknown;
  while (Date.now() < deadline) {
    try {
      if (await check()) return;
    } catch (e) {
      lastError = e;
    }
    await new Promise((r) => setTimeout(r, 2000));
  }
  throw new Error(`Timed out waiting for ${what}${lastError ? ` (${String(lastError)})` : ''}`);
}
