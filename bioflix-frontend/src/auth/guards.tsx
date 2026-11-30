import type { ReactNode } from 'react';
import { Navigate, useLocation } from 'react-router-dom';
import { Loading } from '../components/Loading';
import { useAuth } from './AuthContext';

/** Gateway routes with auth "required": bookings, payments, tickets, notifications, user profile. */
export function RequireAuth({ children }: { children: ReactNode }) {
  const { isAuthenticated, isLoading } = useAuth();
  const location = useLocation();

  if (isLoading) return <Loading label="Checking login…" />;
  if (!isAuthenticated) {
    return <Navigate to="/login" replace state={{ from: location.pathname + location.search }} />;
  }
  return <>{children}</>;
}

/** UI-only guard. The services enforce ADMIN themselves (from X-User-Role set by the gateway). */
export function RequireAdmin({ children }: { children: ReactNode }) {
  const { isAuthenticated, isLoading, isAdmin } = useAuth();
  const location = useLocation();

  if (isLoading) return <Loading label="Checking access…" />;
  if (!isAuthenticated) {
    return <Navigate to="/login" replace state={{ from: location.pathname + location.search }} />;
  }
  if (!isAdmin) {
    return (
      <div className="page">
        <div className="alert alert-error">This area is for administrators only.</div>
      </div>
    );
  }
  return <>{children}</>;
}
