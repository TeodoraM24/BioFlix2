import { NavLink, Outlet, useNavigate } from 'react-router-dom';
import { useAuth } from '../auth/AuthContext';
import { config } from '../config';

export function Layout() {
  const { isAuthenticated, isAdmin, user, logout, profileError } = useAuth();
  const navigate = useNavigate();

  const navClass = ({ isActive }: { isActive: boolean }) => (isActive ? 'nav-link active' : 'nav-link');

  return (
    <div className="app">
      <header className="topbar">
        <div className="topbar-inner">
          <NavLink to="/" className="brand">
            Bio<span>Flix</span>
          </NavLink>
          <nav className="nav">
            <NavLink to="/" end className={navClass}>
              Movies
            </NavLink>
            {isAuthenticated && (
              <>
                <NavLink to="/bookings" className={navClass}>
                  My bookings
                </NavLink>
                <NavLink to="/tickets" className={navClass}>
                  Tickets
                </NavLink>
                <NavLink to="/notifications" className={navClass}>
                  Messages
                </NavLink>
              </>
            )}
            {isAdmin && (
              <NavLink to="/admin" className={navClass}>
                Admin
              </NavLink>
            )}
          </nav>
          <div className="nav-user">
            {isAuthenticated ? (
              <>
                <NavLink to="/profile" className={navClass}>
                  {user?.fullName ?? 'Profile'}
                </NavLink>
                <button
                  type="button"
                  className="btn btn-ghost btn-small"
                  onClick={() => {
                    logout();
                    navigate('/');
                  }}
                >
                  Log out
                </button>
              </>
            ) : (
              <NavLink to="/login" className="btn btn-primary btn-small">
                Log in
              </NavLink>
            )}
          </div>
        </div>
      </header>

      {isAuthenticated && profileError && (
        <div className="banner">
          Could not load your profile: {profileError.detail || profileError.title}
          {profileError.status === 403 && ' – log out and use another account.'}
        </div>
      )}

      <main className="main">
        <Outlet />
      </main>

      <footer className="footer">
        BioFlix · all times in Copenhagen time
        {config.authMode === 'dev' && <span className="dev-pill">dev login</span>}
      </footer>
    </div>
  );
}
