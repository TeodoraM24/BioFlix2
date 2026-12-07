# payment-service

Betalinger via Stripe Checkout (hosted), refunderinger og kvitteringer. Port **8084**, PostgreSQL `payments_db`.
Taler med resten via RabbitMQ (`cinema.events`).

- **REST API v1:** `/api/v1/payments` – Swagger UI på `/swagger-ui.html`, OpenAPI-spec på `/v3/api-docs`.
- **Events:** [`docs/asyncapi.yaml`](docs/asyncapi.yaml) (AsyncAPI 3.0) – hvad vi publicerer og lytter på.
- **Logs:** hver linje har `[payment-service,<bookingId>]` – samme correlationId som i booking-service og i eventene.
- **Metrics:** `/actuator/prometheus` med forretningsmetrikkerne `bioflix_payments{status=...}` (betalinger pr. status,
  talt i databasen) og `bioflix_outbox_pending` (events, RabbitMQ endnu ikke har bekræftet).

## Kør lokalt med rigtig Stripe (testnøgler – standard)
1. Opret en gratis Stripe-konto, slå **Test mode** til og kopiér `sk_test_...` (Developers → API keys).
2. Installér Stripe CLI og videresend webhooks:
   ```
   stripe login
   stripe listen --forward-to localhost:8084/api/v1/payments/webhook/stripe
   ```
   Kopiér den `whsec_...`, den skriver ud. Kører hele systemet med `docker compose`, har payment-service ingen port
   på din maskine – send så webhooks gennem gatewayen: `--forward-to localhost:8090/api/v1/payments/webhook/stripe`.
3. Sæt i Run Configuration (aldrig i Git) – eller, med `docker compose`, i en `.env`-fil i roden af repoet
   (`STRIPE_ENABLED=true` + de to nøgler; `.env` er i `.gitignore`):
   ```
   STRIPE_SECRET_KEY=sk_test_...
   STRIPE_WEBHOOK_SECRET=whsec_...
   ```
4. Betal med testkortet `4242 4242 4242 4242`, en vilkårlig fremtidig dato og CVC.

Servicen starter ikke, hvis Stripe er slået til, og nøglerne mangler (tydelig fejlbesked).

### Uden Stripe-konto (dev-mode)
`STRIPE_ENABLED=false`: ingen kald til Stripe. Simulér resultatet i stedet:
`POST /api/v1/payments/dev/{bookingId}/succeed` eller `/fail`.

| Variabel | Standard | |
|---|---|---|
| `DB_HOST` / `DB_PORT` / `DB_NAME` | localhost / 5432 / payments_db | Tabeller oprettes af **Flyway** |
| `RABBITMQ_HOST` / `RABBITMQ_PORT` | localhost / 5672 | |
| `STRIPE_ENABLED` | true | |
| `STRIPE_SUCCESS_URL` / `STRIPE_CANCEL_URL` | localhost:5173/booking/... | `{BOOKING_ID}` erstattes |
| `STRIPE_CHECKOUT_VALID_FOR` | 30m | Stripe kræver mindst 30 minutter |

## Flow
1. `booking.created` → betaling `PENDING` (ingen Stripe-kald endnu).
2. Klienten kalder `GET /api/v1/payments/booking/{bookingId}` → Stripe Checkout-link oprettes (gyldigt 30 min)
   og vises i `checkoutUrl`. 404 lige efter bookingen = eventet er ikke nået frem endnu, prøv igen.
3. Webhook `checkout.session.completed` → `COMPLETED` + `payment.completed` (Booking bekræfter).
   `checkout.session.expired` (det aktuelle link) / `async_payment_failed` → `FAILED` + `payment.failed`.
4. `booking.cancelled` → betalt: refundering (`REFUNDED` + `payment.refunded`). Ikke betalt: `CANCELLED`,
   og Checkout-siden lukkes i Stripe.
5. **Betaling efter annullering** (kunden betalte, lige da bookingen udløb): refunderes med det samme
   (`PAID_AFTER_CANCEL`), og der sendes kun `payment.refunded`.

Stripe-webhooks gemmes i `stripe_webhook_events`, så Stripes genforsøg ignoreres. Refunderinger sendes med en
idempotency key, så samme betaling aldrig refunderes to gange.

## Endpoints (API v1)
`X-User-Id` (UUID) og `X-User-Role` sættes af gateway'en. Fuld beskrivelse i Swagger UI: `http://localhost:8084/swagger-ui.html`.

| Metode | Sti | Beskrivelse |
|---|---|---|
| GET | `/api/v1/payments/booking/{bookingId}` | Betalingen + `checkoutUrl` (ejeren eller ADMIN) |
| GET | `/api/v1/payments/me` | Mine betalinger |
| GET | `/api/v1/payments?status=&limit=` | Alle betalinger – kræver `X-User-Role: ADMIN` |
| POST | `/api/v1/payments/webhook/stripe` | Stripe webhooks (signaturen tjekkes) |
| POST | `/api/v1/payments/dev/{bookingId}/succeed\|fail` | Kun i dev-mode |

**Versionering:** en ændring, der ikke er bagudkompatibel, får en ny sti (`/api/v2/...`), mens v1 kører videre et stykke
tid. De gamle stier uden version (`/api/payments/...`) virker stadig med præcis samme svar, indtil gateway'en og
frontenden er flyttet til v1 – de står ikke i OpenAPI-spec'en, så nye klienter bruger v1.

**Correlation id:** send evt. `X-Correlation-Id`; når bookingen er kendt, bruges bookingId (som i eventene).

## Events (`cinema.events`, envelope `{eventId, type, version, occurredAt, producer, correlationId, data}`)
Lytter på kø `payment-service.booking-events` (`booking.created`, `booking.cancelled`) – idempotent via
`processed_events`, dead-letter i `payment-service.dead-letter`.

Publicerer via outbox (correlationId = bookingId):

| Event | data |
|---|---|
| `payment.completed` | paymentId, bookingId, userId, amount, currency, receiptNumber, receiptUrl |
| `payment.failed` | paymentId, bookingId, userId, reason |
| `payment.refunded` | paymentId, refundId, bookingId, userId, amount, currency |

## Tests
`mvn verify` (kræver Docker Desktop til integrationstesten). Stripe kaldes aldrig, så der skal ingen nøgler til.

| Slags | Klasser |
|---|---|
| Unit (Mockito) | `PaymentServiceTest`, `StripeWebhookServiceTest`, `BookingEventListenerTest`, `OutboxRelayTest`, `OutboxServiceTest` |
| Entity/regler | `PaymentTest`, `StripePropertiesTest` |
| Stripe uden netværk | `StripeGatewayTest` – dev-mode, opstartstjek og webhooks, vi selv signerer præcis som Stripe (HMAC-SHA256) |
| Web | `PaymentControllerTest` (`@WebMvcTest`, v1 + gamle stier), `CorrelationIdFilterTest` |
| Integration | `PaymentFlowIntegrationTest` – Postgres + RabbitMQ i Testcontainers |

JaCoCo laver coverage-rapporten i `mvn verify`; SonarCloud (projekt `teodoram24_payment-service`) bruger den.

## CI
`.github/workflows/payment-service.yml` (i roden af monorepoet): `test` → `static-analysis` (SonarCloud, quality
gate skal bestå) → `build-push-image` (kun på `main`), som pusher `umairtafail/payment-service:latest` og `:<sha>`.
Secrets: `SONAR_TOKEN`, `DOCKERHUB_USERNAME_UMAIR`, `DOCKERHUB_TOKEN_UMAIR`. Stripe-nøglerne skal **ikke** i CI.

## Kubernetes (Docker Desktop)
| Fil | Indhold |
|---|---|
| `kubernetes/payment-service/deployment.yaml` | 2 pods, probes (`/actuator/health/readiness` og `/liveness`), Prometheus-annotationer, JSON-logs |
| `kubernetes/payment-service/service.yaml` | **ClusterIP** på 8084 – kun gatewayen må kunne nå servicen |
| `kubernetes/payment-service/hpa.yaml` | Autoscaling 2–5 pods ved CPU over 70 % (kræver metrics-server) |
| `kubernetes/payment-service/secret.yaml` | DB-brugernavn og -kode (`payment-service-secret`) |
| `kubernetes/payment-postgres/` | Postgres 17 med en PersistentVolumeClaim på 1 Gi |

Flere pods er sikre: outbox-relayet bruger `FOR UPDATE SKIP LOCKED`, consumerne er idempotente (`processed_events`),
og Stripe-webhooks dedupliceres i `stripe_webhook_events`. Imaget er `umairtafail/payment-service:latest` fra CI.

I Kubernetes kører payment-service som standard i **dev mode** (`STRIPE_ENABLED=false`), ligesom i docker compose –
der skal ingen Stripe-konto til, og frontenden viser "Simulate payment"-knapperne. Til rigtig Stripe (test mode)
lægges nøglerne i en Secret, der oprettes i hånden (aldrig i Git), og `STRIPE_ENABLED` sættes til `"true"` i
`deployment.yaml`:
```
kubectl create secret generic stripe-keys \
  --from-literal=STRIPE_SECRET_KEY=sk_test_... \
  --from-literal=STRIPE_WEBHOOK_SECRET=whsec_...
kubectl apply -R -f kubernetes
```
Stripe CLI på din egen maskine (servicen er ClusterIP, så brug en midlertidig port-forward):
```
kubectl port-forward svc/payment-service 8084:8084
stripe listen --forward-to localhost:8084/api/v1/payments/webhook/stripe
```
