import { Navigate, Route, Routes } from 'react-router-dom';
import { RequireAdmin, RequireAuth } from './auth/guards';
import { Layout } from './components/Layout';
import { BookingDetailPage } from './pages/BookingDetailPage';
import { LoginPage } from './pages/LoginPage';
import { MovieDetailPage } from './pages/MovieDetailPage';
import { MoviesPage } from './pages/MoviesPage';
import { MyBookingsPage } from './pages/MyBookingsPage';
import { MyTicketsPage } from './pages/MyTicketsPage';
import { NotFoundPage } from './pages/NotFoundPage';
import { NotificationsPage } from './pages/NotificationsPage';
import { PaymentPage } from './pages/PaymentPage';
import { PaymentReturnPage } from './pages/PaymentReturnPage';
import { ProfilePage } from './pages/ProfilePage';
import { SeatSelectionPage } from './pages/SeatSelectionPage';
import { AdminBookingsPage } from './pages/admin/AdminBookingsPage';
import { AdminHallsPage } from './pages/admin/AdminHallsPage';
import { AdminLayout } from './pages/admin/AdminLayout';
import { AdminMoviesPage } from './pages/admin/AdminMoviesPage';
import { AdminNotificationsPage } from './pages/admin/AdminNotificationsPage';
import { AdminPaymentsPage } from './pages/admin/AdminPaymentsPage';
import { AdminScanPage } from './pages/admin/AdminScanPage';
import { AdminShowtimesPage } from './pages/admin/AdminShowtimesPage';
import { AdminUsersPage } from './pages/admin/AdminUsersPage';

/**
 * Frontend routes. Which backend each page calls (all through the gateway):
 *   /                        catalog   GET /api/v1/movies                    public
 *   /movies/:slug            catalog   GET /api/v1/movies/slug/{slug} (+showtimes)  public
 *   /showtimes/:id           booking   GET /api/v1/bookings/showtimes/{id}/seats    public, POST /api/v1/bookings
 *   /bookings/:id/pay        booking + payment (poll), dev simulate / Stripe redirect
 *   /booking/success|cancelled  Stripe Checkout return URLs (payment-service STRIPE_SUCCESS_URL / CANCEL_URL)
 *   /bookings, /bookings/:id booking + ticket + payment
 *   /tickets                 ticket    GET /api/v1/tickets/me
 *   /notifications           notification GET /api/v1/notifications/me
 *   /profile                 user      /api/v1/users/me
 *   /admin/*                 ADMIN endpoints of every service
 */
export default function App() {
  return (
    <Routes>
      <Route element={<Layout />}>
        <Route index element={<MoviesPage />} />
        <Route path="movies/:slug" element={<MovieDetailPage />} />
        <Route path="showtimes/:id" element={<SeatSelectionPage />} />
        <Route path="login" element={<LoginPage />} />

        <Route
          path="bookings"
          element={
            <RequireAuth>
              <MyBookingsPage />
            </RequireAuth>
          }
        />
        <Route
          path="bookings/:id"
          element={
            <RequireAuth>
              <BookingDetailPage />
            </RequireAuth>
          }
        />
        <Route
          path="bookings/:id/pay"
          element={
            <RequireAuth>
              <PaymentPage />
            </RequireAuth>
          }
        />
        <Route
          path="booking/success"
          element={
            <RequireAuth>
              <PaymentReturnPage outcome="success" />
            </RequireAuth>
          }
        />
        <Route
          path="booking/cancelled"
          element={
            <RequireAuth>
              <PaymentReturnPage outcome="cancelled" />
            </RequireAuth>
          }
        />
        <Route
          path="tickets"
          element={
            <RequireAuth>
              <MyTicketsPage />
            </RequireAuth>
          }
        />
        <Route
          path="notifications"
          element={
            <RequireAuth>
              <NotificationsPage />
            </RequireAuth>
          }
        />
        <Route
          path="profile"
          element={
            <RequireAuth>
              <ProfilePage />
            </RequireAuth>
          }
        />

        <Route
          path="admin"
          element={
            <RequireAdmin>
              <AdminLayout />
            </RequireAdmin>
          }
        >
          <Route index element={<Navigate to="movies" replace />} />
          <Route path="movies" element={<AdminMoviesPage />} />
          <Route path="showtimes" element={<AdminShowtimesPage />} />
          <Route path="halls" element={<AdminHallsPage />} />
          <Route path="bookings" element={<AdminBookingsPage />} />
          <Route path="payments" element={<AdminPaymentsPage />} />
          <Route path="users" element={<AdminUsersPage />} />
          <Route path="notifications" element={<AdminNotificationsPage />} />
          <Route path="scan" element={<AdminScanPage />} />
        </Route>

        <Route path="*" element={<NotFoundPage />} />
      </Route>
    </Routes>
  );
}
