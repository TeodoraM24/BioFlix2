# booking-service

Reservations and seats. Port **8083**, PostgreSQL `bookings_db`. Gets the showtime, hall and prices from
catalog-service over gRPC and talks to the other services through RabbitMQ (`cinema.events`).

**Run `mvn compile` the first time** – the gRPC stub is generated from `src/main/proto/catalog.proto`
(copied unchanged from Catalog-Service – never change it in only one place).

## Documentation
| | |
|---|---|
| **Swagger UI** (REST) | http://localhost:8083/swagger-ui.html |
| OpenAPI spec (JSON) | http://localhost:8083/v3/api-docs |
| **AsyncAPI** (events) | [`docs/asyncapi.yaml`](docs/asyncapi.yaml) – can be viewed in [AsyncAPI Studio](https://studio.asyncapi.com) |
| Metrics (Prometheus) | http://localhost:8083/actuator/prometheus |
| Health | http://localhost:8083/actuator/health (`/liveness`, `/readiness` for Kubernetes) |

## Run locally
The whole system: `java StartBioFlix.java` or `docker compose up --build -d` in the repo root. Only booking-service
from IntelliJ:
- Postgres with the database `bookings_db` (postgres/postgres – can be overridden with `DB_USER`/`DB_PASSWORD`).
  The tables are created by **Flyway** (`src/main/resources/db/migration`), not by Hibernate.
- RabbitMQ on 5672 (guest/guest): `docker run -d --name rabbitmq -p 5672:5672 -p 15672:15672 rabbitmq:4-management`.
  Booking declares its own queue and dead-letter queue at startup.
- Catalog-Service running (gRPC on 9090), otherwise the booking endpoints answer 503.

| Variable | Default | |
|---|---|---|
| `DB_HOST` / `DB_PORT` / `DB_NAME` | localhost / 5432 / bookings_db | |
| `RABBITMQ_HOST` / `RABBITMQ_PORT` | localhost / 5672 | |
| `CATALOG_GRPC_HOST` / `CATALOG_GRPC_PORT` | localhost / 9090 | |
| `CATALOG_CACHE_TTL` | 30s | How long showtime data from Catalog is cached |
| `BOOKING_HOLD_MINUTES` | 15 | How long the seats are held while the customer pays |
| `LOGGING_STRUCTURED_FORMAT_CONSOLE` | – | Set to `ecs` for JSON logs (done in Kubernetes) |

## REST API – version 1
All paths are under **`/api/v1/bookings`**. A change that is not backwards compatible gets a new path
(`/api/v2/...`), while v1 keeps running for a while. `X-User-Id` (UUID) and `X-User-Role` are set by the gateway
(which removes them if the client sends them itself). Without the gateway you send them yourself.

| Method | Path | Description |
|---|---|---|
| POST | `/api/v1/bookings` | `{"showtimeId":"...","seats":[{"row":"F","number":7}]}` → 201, status `PENDING_PAYMENT`. Optional header `Idempotency-Key` |
| GET | `/api/v1/bookings/me` | My bookings |
| GET | `/api/v1/bookings/{id}` | One booking (the owner or ADMIN) |
| POST | `/api/v1/bookings/{id}/cancel` | The customer cancels (refunded if paid). Idempotent |
| GET | `/api/v1/bookings?status=&limit=` | All bookings – requires `X-User-Role: ADMIN` |
| GET | `/api/v1/bookings/showtimes/{showtimeId}/seats` | Seat map from Catalog with taken seats marked (public) |

Seat type and price come from Catalog's price list per seat type – never from the client. Amounts are in øre.
At most 10 seats per booking.

Errors: 400 invalid seat/request or more than 10 seats · 401 missing `X-User-Id` · 403 requires ADMIN · 404 unknown
booking/showtime (also other users' bookings) · 409 the seat is taken, the showtime has started or is cancelled, or
the `Idempotency-Key` was used for another request · 503 Catalog is down (timeout 2 s + circuit breaker).

### Idempotent requests
- **Create:** the client sends `Idempotency-Key: <uuid>` (made once per click on "Book"). If the same request is
  sent again with the same key (double click, network error, retry), the booking that was already created is
  returned with the header `Idempotent-Replayed: true` – no new booking is created and no new `booking.created` is
  sent. The key is unique per user (unique index `(user_id, idempotency_key)`), so two simultaneous requests with
  the same key also give only one booking. The same key with other seats → 409.
- **Cancel:** a booking the customer has already cancelled is returned again with 200 (no new event).
- **Events:** incoming events are idempotent through `processed_events` (see below).

## Status
`PENDING_PAYMENT` → `CONFIRMED` (payment.completed) · `CANCELLED` (the customer / payment.failed) ·
`EXPIRED` (not paid before `expires_at`; the expiry job runs every minute).

**Expiry can never cancel a confirmed booking:** the job only finds `PENDING_PAYMENT` bookings with
`expires_at < now`, and `expire()` loads the booking again and checks the status inside the transaction. If
payment.completed and the job hit the same booking at the same time, one of them gets an optimistic-lock error
(`@Version`) instead of overwriting the other. The entity only allows `confirm()`/`expire()` from `PENDING_PAYMENT`.

Double booking is prevented by the partial unique index
`(showtime_id, seat_row, seat_number) WHERE NOT released` on `booking_seats`. Cancelled/expired seats are marked
`released` and stay as history (nothing is deleted).

## Caching
Showtime data from Catalog (hall, seats, prices, start time) is cached for 30 seconds (Caffeine, cache
`showtimes`), so many customers looking at the same seat map do not each call Catalog. Which seats are **taken** is
never cached – it comes from Booking's own database. Errors are not cached. Downside: a price change in Catalog
only shows up after up to 30 seconds.

## Logging and monitoring
- Every log line has `correlationId` = bookingId (e.g. `INFO [booking-service,9f6c2a1e-…]`), the same value as
  `correlationId` in the event envelope, so one booking can be followed through the logs of every service. If the
  header `X-Correlation-Id` is sent, it is used until the booking is known. In Kubernetes the log is JSON, and the
  correlationId is the field `correlationId`.
- The correlationId is also sent with the gRPC call to Catalog as the metadata `x-correlation-id`
  (`CorrelationIdClientInterceptor`), so the call can be followed in both services' logs.
- Prometheus metrics on `/actuator/prometheus` (HTTP calls, JVM, database pool, RabbitMQ) with the tag
  `application=booking-service`, plus business metrics (`BookingMetrics`):
  - `bioflix_bookings{status=...}` – number of bookings per status, counted in the database (same value in every
    pod – use `max` in Grafana)
  - `bioflix_outbox_pending` – events in the outbox that RabbitMQ has not confirmed yet (rises if RabbitMQ is down)

## Events (`cinema.events`, envelope `{eventId, type, version, occurredAt, producer, correlationId, data}`)
Full description with schemas: [`docs/asyncapi.yaml`](docs/asyncapi.yaml). Published through the **outbox**
(`outbox_events` + `OutboxRelay`), correlationId = bookingId:

| Event | data |
|---|---|
| `booking.created` | bookingId, userId, showtimeId, amount, currency, seats[], expiresAt |
| `booking.confirmed` | bookingId, userId, showtimeId, movieTitle, hallName, startsAt, seats[] (+ totalAmount, currency) |
| `booking.cancelled` | bookingId, userId, reason (USER / PAYMENT_FAILED / EXPIRED), wasPaid (+ movieTitle, startsAt) |

`seats[]`: `{"row":"F","number":7,"type":"STANDARD","price":13500}`

Listens on the queue `booking-service.payment-events` (idempotent through `processed_events`, dead-letter in
`booking-service.dead-letter` after 1 attempt + 4 retries):
- `payment.completed` → `CONFIRMED` + booking.confirmed. If the payment arrives after `expires_at`, the booking is
  not confirmed: it becomes `EXPIRED`, and booking.cancelled is sent with `wasPaid: true`, so Payment refunds.
- `payment.failed` → `CANCELLED` (PAYMENT_FAILED), the seats are released.

## Database versioning
Flyway migrations in `src/main/resources/db/migration` (`V1__init.sql`, `V2__idempotency_key.sql`). A schema change
is always a new migration – a migration that has run is never edited.

## Tests
`mvn verify` (needs Docker Desktop for the integration test).

| Kind | Classes |
|---|---|
| Entity/rules | `BookingTest` – status transitions, price sum, expiry time |
| Unit (Mockito) | `PaymentEventListenerTest`, `OutboxRelayTest`, `BookingExpiryJobTest` |
| gRPC client | `CatalogClientTest` (timeout, circuit breaker), `CatalogClientCachingTest`, `CorrelationIdClientInterceptorTest` |
| Web | `BookingControllerTest` (`@WebMvcTest` – 401/403, validation, 409/503, idempotency), `CorrelationIdFilterTest` |
| Metrics | `BookingMetricsTest` – `bioflix_bookings{status}` and `bioflix_outbox_pending` |
| Integration | `BookingFlowIntegrationTest` – Postgres + RabbitMQ in Testcontainers |

JaCoCo creates the coverage report in `mvn verify`; SonarCloud (project `teodoram24_booking-service`) uses it.

## CI
`.github/workflows/booking-service.yml` (in the root of the monorepo): `test` → `static-analysis` (SonarCloud, the
quality gate must pass) → `build-push-image` (only on `main`), which pushes `umairtafail/booking-service:latest` and
`:<sha>`. Secrets: `SONAR_TOKEN`, `DOCKERHUB_USERNAME_UMAIR`, `DOCKERHUB_TOKEN_UMAIR`.

## Kubernetes (Docker Desktop)
| File | Contents |
|---|---|
| `kubernetes/booking-service/deployment.yaml` | 2 pods, probes (`/actuator/health/readiness` and `/liveness`), Prometheus annotations, JSON logs |
| `kubernetes/booking-service/service.yaml` | **ClusterIP** on 8083 – only the gateway should reach the service |
| `kubernetes/booking-service/hpa.yaml` | Autoscaling 2–5 pods at CPU above 70 % (needs metrics-server) |
| `kubernetes/booking-service/secret.yaml` | DB username and password (`booking-service-secret`) |
| `kubernetes/booking-postgres/` | Postgres 17 with a 1 Gi PersistentVolumeClaim |

Several pods are safe: the outbox relay uses `FOR UPDATE SKIP LOCKED`, the consumers are idempotent
(`processed_events`), and if the expiry job runs in several pods at the same time, `expire()` checks the status in
the transaction and `@Version` stops two pods from changing the same booking. The cache is per pod (30 s), so it
does not matter that two pods each have their own.

The image is `umairtafail/booking-service:latest` from CI. It expects `rabbitmq` and `catalog-service` to be running
in the cluster already – the easiest is to deploy the whole system with `java DeployBioFlix.java` from the repo
root. Only booking-service:
```
kubectl apply -R -f kubernetes
kubectl get pods,hpa
kubectl logs deploy/booking-service
```
