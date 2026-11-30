import { NavLink, Outlet } from 'react-router-dom';

const LINKS = [
  { to: '/admin/movies', label: 'Movies' },
  { to: '/admin/showtimes', label: 'Showtimes' },
  { to: '/admin/halls', label: 'Halls' },
  { to: '/admin/bookings', label: 'Bookings' },
  { to: '/admin/payments', label: 'Payments' },
  { to: '/admin/users', label: 'Users' },
  { to: '/admin/notifications', label: 'Notifications' },
  { to: '/admin/scan', label: 'Scan tickets' },
];

/**
 * Admin area. Every admin endpoint is protected by the service itself (X-User-Role: ADMIN, set by the gateway
 * from user-service) – hiding the UI is just convenience.
 */
export function AdminLayout() {
  return (
    <div className="page">
      <h1>Admin</h1>
      <nav className="subnav">
        {LINKS.map((l) => (
          <NavLink key={l.to} to={l.to} className={({ isActive }) => (isActive ? 'tab active' : 'tab')}>
            {l.label}
          </NavLink>
        ))}
      </nav>
      <Outlet />
    </div>
  );
}
