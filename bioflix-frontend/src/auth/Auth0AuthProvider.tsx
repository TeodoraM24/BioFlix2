import { Auth0Provider, useAuth0 } from '@auth0/auth0-react';
import { useCallback, useMemo, useRef, type ReactNode } from 'react';
import { configureApiAuth } from '../api/client';
import { config } from '../config';
import { AuthContext, type AuthState, type LoginOptions } from './AuthContext';
import { useUserProfile } from './useUserProfile';

/**
 * Real Auth0 login (user-service WITHOUT the dev profile).
 *
 * Auth0 setup checklist (matches user-service's README):
 *  - Application type: Single Page Application
 *  - Allowed Callback URLs / Logout URLs / Web Origins: http://localhost:5173
 *  - API with identifier = AUTH0_AUDIENCE (default https://api.cinema.local) → VITE_AUTH0_AUDIENCE
 *  - Post-Login Action that adds https://cinema.local/email and https://cinema.local/name to the ACCESS token,
 *    otherwise user-service answers 401 (no email claim).
 */
export function Auth0AuthProvider({ children }: { children: ReactNode }) {
  if (!config.auth0.domain || !config.auth0.clientId) {
    return (
      <div className="page">
        <div className="alert alert-error">
          VITE_AUTH_MODE=auth0 but VITE_AUTH0_DOMAIN / VITE_AUTH0_CLIENT_ID are not set. See .env.example.
        </div>
      </div>
    );
  }

  return (
    <Auth0Provider
      domain={config.auth0.domain}
      clientId={config.auth0.clientId}
      authorizationParams={{
        redirect_uri: window.location.origin,
        audience: config.auth0.audience,
        scope: 'openid profile email',
      }}
      cacheLocation="localstorage"
      useRefreshTokens
      onRedirectCallback={(appState) => {
        // Auth0Provider sits outside the router, so use the History API directly.
        const target = (appState as { returnTo?: string } | undefined)?.returnTo ?? '/';
        window.history.replaceState({}, document.title, target);
        window.dispatchEvent(new PopStateEvent('popstate'));
      }}
    >
      <Auth0Bridge>{children}</Auth0Bridge>
    </Auth0Provider>
  );
}

function Auth0Bridge({ children }: { children: ReactNode }) {
  const { isAuthenticated, isLoading, loginWithRedirect, logout: auth0Logout, getAccessTokenSilently, user } =
    useAuth0();

  const authRef = useRef(isAuthenticated);
  authRef.current = isAuthenticated;

  const logout = useCallback(() => {
    void auth0Logout({ logoutParams: { returnTo: window.location.origin } });
  }, [auth0Logout]);

  configureApiAuth(async () => {
    if (!authRef.current) return null;
    return (await getAccessTokenSilently({ authorizationParams: { audience: config.auth0.audience } })) ?? null;
  }, logout);

  // The Auth0 user's sub is a stable key to (re)load the profile.
  const profile = useUserProfile(isAuthenticated ? (user?.sub ?? 'auth0') : null);

  const login = useCallback(
    async (options?: LoginOptions) => {
      await loginWithRedirect({ appState: { returnTo: options?.returnTo ?? '/' } });
    },
    [loginWithRedirect],
  );

  const value = useMemo<AuthState>(
    () => ({
      mode: 'auth0',
      isLoading: isLoading || profile.loading || (isAuthenticated && !profile.user && !profile.error),
      isAuthenticated,
      user: profile.user,
      isAdmin: profile.user?.role === 'ADMIN',
      profileError: profile.error,
      login,
      logout,
      refreshUser: profile.reload,
    }),
    [isLoading, isAuthenticated, profile.loading, profile.user, profile.error, profile.reload, login, logout],
  );

  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>;
}
