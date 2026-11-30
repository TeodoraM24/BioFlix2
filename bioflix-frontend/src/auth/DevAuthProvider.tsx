import { useCallback, useMemo, useRef, useState, type ReactNode } from 'react';
import { configureApiAuth } from '../api/client';
import { userApi } from '../api/endpoints';
import { AuthContext, type AuthState, type LoginOptions } from './AuthContext';
import { useUserProfile } from './useUserProfile';

const STORAGE_KEY = 'bioflix.devToken';

interface StoredToken {
  token: string;
  expiresAt: number;
}

function readStored(): StoredToken | null {
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    if (!raw) return null;
    const parsed = JSON.parse(raw) as StoredToken;
    // 30 s margin so we never send a token that expires mid-request
    if (!parsed.token || parsed.expiresAt - 30_000 < Date.now()) {
      localStorage.removeItem(STORAGE_KEY);
      return null;
    }
    return parsed;
  } catch {
    return null;
  }
}

/**
 * Dev mode: user-service runs with the "dev" profile and issues HS256 test tokens on POST /api/v1/dev/token.
 * Same token format as Auth0 (custom email/name claims), so the rest of the system can't tell the difference.
 */
export function DevAuthProvider({ children }: { children: ReactNode }) {
  const [stored, setStored] = useState<StoredToken | null>(() => readStored());
  const storedRef = useRef(stored);
  storedRef.current = stored;

  const logout = useCallback(() => {
    localStorage.removeItem(STORAGE_KEY);
    setStored(null);
  }, []);

  // Set synchronously during render: child effects run before parent effects,
  // and pages may fire requests in their first effect.
  configureApiAuth(async () => {
    const current = storedRef.current;
    if (!current) return null;
    if (current.expiresAt - 30_000 < Date.now()) return null;
    return current.token;
  }, logout);

  const profile = useUserProfile(stored?.token ?? null);

  const login = useCallback(async (options?: LoginOptions) => {
    if (!options?.dev) throw new Error('Dev login needs a sub / email');
    const response = await userApi.devToken(options.dev);
    const next: StoredToken = {
      token: response.access_token,
      expiresAt: Date.now() + response.expires_in * 1000,
    };
    localStorage.setItem(STORAGE_KEY, JSON.stringify(next));
    storedRef.current = next;
    setStored(next);
  }, []);

  const value = useMemo<AuthState>(
    () => ({
      mode: 'dev',
      // Also "loading" in the render between getting a token and the profile request starting
      isLoading: profile.loading || (!!stored && !profile.user && !profile.error),
      isAuthenticated: !!stored,
      user: profile.user,
      isAdmin: profile.user?.role === 'ADMIN',
      profileError: profile.error,
      login,
      logout,
      refreshUser: profile.reload,
    }),
    [stored, profile.loading, profile.user, profile.error, profile.reload, login, logout],
  );

  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>;
}
