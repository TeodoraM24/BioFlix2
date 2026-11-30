import { useCallback, useEffect, useState } from 'react';
import { ApiError } from '../api/client';
import { userApi } from '../api/endpoints';
import type { UserResponse } from '../api/types';

/**
 * Loads the caller's profile from user-service once a token exists.
 * The first call also creates the user in users_db (and triggers the welcome e-mail).
 */
export function useUserProfile(tokenKey: string | null) {
  const [user, setUser] = useState<UserResponse | null>(null);
  const [error, setError] = useState<ApiError | null>(null);
  const [loading, setLoading] = useState<boolean>(!!tokenKey);

  const load = useCallback(async (signal?: AbortSignal) => {
    setLoading(true);
    try {
      const me = await userApi.me(signal);
      setUser(me);
      setError(null);
    } catch (e) {
      if (e instanceof DOMException && e.name === 'AbortError') return;
      setUser(null);
      setError(e instanceof ApiError ? e : new ApiError(0, 'Error', String(e)));
    } finally {
      if (!signal?.aborted) setLoading(false);
    }
  }, []);

  useEffect(() => {
    if (!tokenKey) {
      setUser(null);
      setError(null);
      setLoading(false);
      return;
    }
    const controller = new AbortController();
    void load(controller.signal);
    return () => controller.abort();
  }, [tokenKey, load]);

  return { user, error, loading, reload: () => load() };
}
