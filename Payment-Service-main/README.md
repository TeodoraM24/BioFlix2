# payment-service

Payments via Stripe Checkout (hosted), refunds and receipts. Port **8084**, PostgreSQL `payments_db`.
Talks to the other services through RabbitMQ (`cinema.events`).

- **REST API v1:** `/api/v1/payments` – Swagger UI at `/swagger-ui.html`, OpenAPI spec at `/v3/api-docs`.
- **Events:** [`docs/asyncapi.yaml`](docs/asyncapi.yaml) (AsyncAPI 3.0) – what we publish and listen to.
- **Logs:** every line has `[payment-service,<bookingId>]` – the same correlationId as in booking-service and in the events.
  In Kubernetes the log is JSON (`LOGGING_STRUCTURED_FORMAT_CONSOLE=ecs`), and the correlationId is the field `correlationId`.
- **Metrics:** `/actuator/prometheus` with the business metrics `bioflix_payments{status=...}` (payments per status,
  counted in the database) and `bioflix_outbox_pending` (events RabbitMQ has not confirmed yet).

## Dev mode (how we run it)
We do not use real Stripe. payment-service runs in **dev mode** (`STRIPE_ENABLED=false`): Stripe is never called,
and no Stripe account or keys are needed. The payment is simulated instead – the frontend shows the
"Simulate payment" buttons, which call:

`POST /api/v1/payments/dev/{bookingId}/succeed` or `/fail`

| Where | Dev mode set by |
|---|---|
| `docker compose` | `STRIPE_ENABLED: ${STRIPE_ENABLED:-false}` in `docker-compose.yml` |
| Kubernetes | `STRIPE_ENABLED: "false"` in `kubernetes/payment-service/deployment.yaml` |
| On its own (IntelliJ / `mvn spring-boot:run`) | Set `STRIPE_ENABLED=false` in the Run Configuration – the default in `application.yml` is `true`, and then the service does not start without Stripe keys |

The Stripe Checkout and webhook integration is still in the code behind `STRIPE_ENABLED` (see Flow), but it is not
used in the project.

| Variable | Default | |
|---|---|---|
| `DB_HOST` / `DB_PORT` / `DB_NAME` | localhost / 5432 / payments_db | Tables are created by **Flyway** |
| `RABBITMQ_HOST` / `RABBITMQ_PORT` | localhost / 5672 | |
| `STRIPE_ENABLED` | true | Set to `false` (dev mode) – done in docker compose and Kubernetes |
| `STRIPE_SUCCESS_URL` / `STRIPE_CANCEL_URL` | localhost:5173/booking/... | `{BOOKING_ID}` is replaced |
| `STRIPE_CHECKOUT_VALID_FOR` | 30m | Stripe requires at least 30 minutes |

## Flow
1. `booking.created` → payment `PENDING` (no Stripe call yet).
2. The client calls `GET /api/v1/payments/booking/{bookingId}` → a Stripe Checkout link is created (valid for 30 min)
   and returned in `checkoutUrl`. A 404 right after the booking means the event has not arrived yet – try again.
3. Webhook `checkout.session.completed` → `COMPLETED` + `payment.completed` (Booking confirms).
   `checkout.session.expired` (the current link) / `async_payment_failed` → `FAILED` + `payment.failed`.
4. `booking.cancelled` → paid: refund (`REFUNDED` + `payment.refunded`). Not paid: `CANCELLED`,
   and the Checkout page is closed in Stripe.
5. **Payment after cancellation** (the customer paid just as the booking expired): refunded immediately
   (`PAID_AFTER_CANCEL`), and only `payment.refunded` is sent.

In dev mode steps 2–3 are replaced by the `/dev/{bookingId}/succeed|fail` endpoints; the rest of the flow is the same.

Stripe webhooks are stored in `stripe_webhook_events`, so Stripe's retries are ignored. Refunds are sent with an
idempotency key, so the same payment is never refunded twice.

## Endpoints (API v1)
`X-User-Id` (UUID) and `X-User-Role` are set by the gateway. Full description in Swagger UI: `http://localhost:8084/swagger-ui.html`.

| Method | Path | Description |
|---|---|---|
| GET | `/api/v1/payments/booking/{bookingId}` | The payment + `checkoutUrl` (the owner or ADMIN) |
| GET | `/api/v1/payments/me` | My payments |
| GET | `/api/v1/payments?status=&limit=` | All payments – requires `X-User-Role: ADMIN` |
| POST | `/api/v1/payments/webhook/stripe` | Stripe webhooks (the signature is checked) |
| POST | `/api/v1/payments/dev/{bookingId}/succeed\|fail` | Dev mode only |

**Versioning:** a change that is not backwards compatible gets a new path (`/api/v2/...`), while v1 keeps running for
a while. The gateway and the frontend use `/api/v1/payments`. The old paths without a version (`/api/payments/...`)
still work with exactly the same responses (for old clients) – they are not in the OpenAPI spec, so new clients use v1.

**Correlation id:** optionally send `X-Correlation-Id`; once the booking is known, the bookingId is used (as in the events).

## Events (`cinema.events`, envelope `{eventId, type, version, occurredAt, producer, correlationId, data}`)
Listens on the queue `payment-service.booking-events` (`booking.created`, `booking.cancelled`) – idempotent through
`processed_events`, dead-letter in `payment-service.dead-letter`.

Publishes through the outbox (correlationId = bookingId):

| Event | data |
|---|---|
| `payment.completed` | paymentId, bookingId, userId, amount, currency, receiptNumber, receiptUrl |
| `payment.failed` | paymentId, bookingId, userId, reason |
| `payment.refunded` | paymentId, refundId, bookingId, userId, amount, currency |

## Tests
`mvn verify` (needs Docker Desktop for the integration test). Stripe is never called, so no keys are needed.

| Kind | Classes |
|---|---|
| Unit (Mockito) | `PaymentServiceTest`, `StripeWebhookServiceTest`, `BookingEventListenerTest`, `OutboxRelayTest`, `OutboxServiceTest` |
| Entity/rules | `PaymentTest`, `StripePropertiesTest` |
| Stripe without network | `StripeGatewayTest` – dev mode, startup check, and webhooks we sign ourselves exactly like Stripe (HMAC-SHA256) |
| Web | `PaymentControllerTest` (`@WebMvcTest`, v1 + old paths), `CorrelationIdFilterTest` |
| Metrics | `PaymentMetricsTest` – `bioflix_payments{status}` and `bioflix_outbox_pending` |
| Integration | `PaymentFlowIntegrationTest` – Postgres + RabbitMQ in Testcontainers |

JaCoCo creates the coverage report in `mvn verify`; SonarCloud (project `teodoram24_payment-service`) uses it.

## CI
`.github/workflows/payment-service.yml` (in the root of the monorepo): `test` → `static-analysis` (SonarCloud, the
quality gate must pass) → `build-push-image` (only on `main`), which pushes `umairtafail/payment-service:latest` and
`:<sha>`. Secrets: `SONAR_TOKEN`, `DOCKERHUB_USERNAME_UMAIR`, `DOCKERHUB_TOKEN_UMAIR`. No Stripe keys in CI.

## Kubernetes (Docker Desktop)
| File | Contents |
|---|---|
| `kubernetes/payment-service/deployment.yaml` | 2 pods, probes (`/actuator/health/readiness` and `/liveness`), Prometheus annotations, JSON logs |
| `kubernetes/payment-service/service.yaml` | **ClusterIP** on 8084 – only the gateway should reach the service |
| `kubernetes/payment-service/hpa.yaml` | Autoscaling 2–5 pods at CPU above 70 % (needs metrics-server) |
| `kubernetes/payment-service/secret.yaml` | DB username and password (`payment-service-secret`) |
| `kubernetes/payment-postgres/` | Postgres 17 with a 1 Gi PersistentVolumeClaim |

Several pods are safe: the outbox relay uses `FOR UPDATE SKIP LOCKED`, the consumers are idempotent
(`processed_events`), and Stripe webhooks are de-duplicated in `stripe_webhook_events`. The image is
`umairtafail/payment-service:latest` from CI.

In Kubernetes payment-service runs in **dev mode** (`STRIPE_ENABLED: "false"`), just like in docker compose – no
Stripe account is needed, and the frontend shows the "Simulate payment" buttons. The Stripe keys in `deployment.yaml`
are `optional`, so the pod starts without them.
