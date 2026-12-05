# bioflix-frontend

React + Vite + TypeScript frontend for BioFlix. It talks **only to the gateway** (port 8080), the single public
entry point of the backend.

## Run

```bash
# 1. Backend (from the repo root) – dev mode: dev tokens + no Stripe
docker compose up --build -d

# 2. Frontend
npm install
cp .env.example .env.local   # optional – defaults work with the compose setup
npm run dev                  # http://localhost:5173
```

Port **5173** matters: the gateway's CORS and payment-service's Stripe success/cancel URLs point there.

> ⚠️ **Gateway fix required.** booking-service's controller is mapped to `/api/v1/bookings`, but the original
> gateway only routes `/api/bookings/**` (forwarded unchanged), so every booking call 404s. Replace
> `Gateway-Service-main/src/main/resources/application.yml` with the patched one (adds `/api/v1/bookings/**` to
> the two booking routes; the old paths still work so `GatewayRoutingIntegrationTest` keeps passing), then
> `docker compose up --build -d gateway-service`.

## How auth works

```
Browser ──Bearer token──► gateway ──GET /api/v1/auth/validate──► user-service
                             │  strips client X-User-Id / X-User-Role, sets them from user-service
                             ▼
                   catalog / booking / payment / ticket / notification
```

- The frontend **only sends `Authorization: Bearer <token>`**, never `X-User-*` headers (the gateway removes them).
- Role (`CUSTOMER` / `ADMIN`) comes from `GET /api/v1/users/me`; the first call also creates the user
  (→ welcome e-mail in Mailpit, http://localhost:8025).
- `VITE_AUTH_MODE=dev` (default): login posts to `POST /api/v1/dev/token`. `admin@bioflix.local` becomes ADMIN.
- `VITE_AUTH_MODE=auth0`: real Auth0 via `@auth0/auth0-react`. Run user-service **without** the `dev` profile
  (`USER_PROFILE= AUTH0_DOMAIN=… AUTH0_AUDIENCE=…`). In Auth0: SPA app with `http://localhost:5173` as callback,
  logout URL and web origin; an API whose identifier equals `VITE_AUTH0_AUDIENCE`; and the Post-Login Action from
  user-service's README (adds the `https://cinema.local/email` / `name` claims to the access token, otherwise 401).

Gateway auth per route (from `application.yml`): catalog GETs and the seat map are public; everything under
bookings, payments, tickets and notifications needs a token; user routes are passed through and user-service
checks the token itself.

## Booking flow (event-driven, so the UI polls)

1. `/showtimes/:id` – public seat map `GET /api/v1/bookings/showtimes/{id}/seats`.
2. **Reserve** – `POST /api/v1/bookings` with an `Idempotency-Key` (new key per seat selection, reused on retry),
   → `PENDING_PAYMENT`, seats held 15 min (countdown shown).
3. `/bookings/:id/pay` – polls `GET /api/v1/payments/booking/{id}` (404 until payment-service has consumed
   `booking.created`).
   - **Stripe**: redirect to `checkoutUrl`; Stripe returns to `/booking/success` or `/booking/cancelled?bookingId=`.
   - **Dev** (`STRIPE_ENABLED=false`): the checkoutUrl points at payment-service's dev endpoint, so the page shows
     "Simulate successful/failed payment" buttons (`POST /api/v1/payments/dev/{id}/succeed|fail`).
4. `payment.completed` → booking `CONFIRMED` → ticket-service issues tickets; `/bookings/:id` polls
   `GET /api/v1/tickets/booking/{id}` until they appear.
5. QR codes (`/api/v1/tickets/{id}/qr`) need the token, so they're fetched as blobs, not plain `<img src>`.

## Pages

| Route | Backend |
|---|---|
| `/` | `GET /api/v1/movies?status=` |
| `/movies/:slug` | `GET /api/v1/movies/slug/{slug}`, `GET /api/v1/movies/{id}/showtimes` |
| `/showtimes/:id` | seat map + `POST /api/v1/bookings` |
| `/bookings/:id/pay` | booking + payment polling, Stripe redirect / dev simulate, cancel |
| `/booking/success`, `/booking/cancelled` | Stripe return URLs |
| `/bookings`, `/bookings/:id` | `GET /api/v1/bookings/me`, booking + tickets + payment, cancel (refund if paid) |
| `/tickets` | `GET /api/v1/tickets/me` |
| `/notifications` | `GET /api/v1/notifications/me` |
| `/profile` | `GET/PUT/DELETE /api/v1/users/me` |
| `/admin/movies` | movie CRUD |
| `/admin/showtimes` | per-movie showtimes, create (prices in kr → øre), cancel |
| `/admin/halls` | list + create (row/seat generator with VIP rows and wheelchair seats) |
| `/admin/bookings`, `/admin/payments`, `/admin/notifications` | admin lists with status filters |
| `/admin/users` | role change, delete |
| `/admin/scan` | `POST /api/v1/tickets/scan` (door scanner) |

## E2E tests

Playwright tests in `e2e/` drive this frontend in a real browser against the whole backend: logins, finding movies,
reserving seats, paying (dev mode) and finding the tickets. The tests start their own copy of the backend
(`docker compose -p bioflix-e2e`, gateway on 18090) and their own frontend on 5174, and remove it again afterwards,
so your normal stack and dev server are never touched. Only Docker is needed:

```bash
npx playwright install chromium   # once
npm run test:e2e
```

Details, test data and the CI pipeline: [e2e/README.md](e2e/README.md).

## Notes

- All money from the backend is in **øre**; times are UTC and shown in Europe/Copenhagen.
- Errors are RFC 9457 problem details; `ErrorMessage` shows `detail` plus any field `errors`.
- Production build: `npm run build` → `dist/`. Serve it behind the same origin as the gateway, or set
  `VITE_API_BASE_URL` to the gateway URL and add the frontend origin to `CORS_ALLOWED_ORIGINS`.

## Structure

```
src/
  api/        client.ts (fetch + token + problem details), endpoints.ts (one object per service), types.ts (DTOs)
  auth/       AuthProvider (dev | Auth0), useAuth(), RequireAuth / RequireAdmin
  hooks/      useAsync, usePolling, useNow
  components/ Layout, SeatMapView, QrImage, TicketCard, BookingSummary, …
  pages/      customer pages + admin/
e2e/          Playwright end-to-end tests (config: playwright.config.ts)
```
