import { createContext, useContext } from 'react';
import type { ApiError } from '../api/client';
import type { DevTokenRequest, UserResponse } from '../api/types';
import type { AuthMode } from '../config';

export interface LoginOptions {
  /** Where to go after login. */
  returnTo?: string;
  /** Dev mode: who to issue a token for. */
  dev?: DevTokenRequest;
}

export interface AuthState {
  mode: AuthMode;
  /** True until we know whether the user is logged in (and their profile is loaded). */
  isLoading: boolean;
  isAuthenticated: boolean;
  /** Profile from user-service (GET /api/v1/users/me). Role decides admin UI. */
  user: UserResponse | null;
  isAdmin: boolean;
  /** e.g. 403 "This account has been deleted" or 409 "email already used". */
  profileError: ApiError | null;
  login: (options?: LoginOptions) => Promise<void>;
  logout: () => void;
  refreshUser: () => Promise<void>;
}

export const AuthContext = createContext<AuthState | null>(null);

export function useAuth(): AuthState {
  const ctx = useContext(AuthContext);
  if (!ctx) throw new Error('useAuth must be used inside an auth provider');
  return ctx;
}
