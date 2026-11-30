import type { ReactNode } from 'react';
import { config } from '../config';
import { Auth0AuthProvider } from './Auth0AuthProvider';
import { DevAuthProvider } from './DevAuthProvider';

/** Picks dev tokens or Auth0 from VITE_AUTH_MODE. The rest of the app only uses useAuth(). */
export function AuthProvider({ children }: { children: ReactNode }) {
  return config.authMode === 'auth0' ? (
    <Auth0AuthProvider>{children}</Auth0AuthProvider>
  ) : (
    <DevAuthProvider>{children}</DevAuthProvider>
  );
}
