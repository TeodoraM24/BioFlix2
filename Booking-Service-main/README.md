# booking-service

Reservationer og sæder. Port **8083**, PostgreSQL `bookings_db`. Henter forestilling, sal og priser fra
catalog-service via gRPC og taler med resten via RabbitMQ (`cinema.events`).

**Kør `mvn compile` første gang** – gRPC-stubben genereres fra `src/main/proto/catalog.proto`
(kopieret uændret fra Catalog-Service – ret den aldrig kun ét sted).

## Dokumentation
| | |
|---|---|
| **Swagger UI** (REST) | http://localhost:8083/swagger-ui.html |
| OpenAPI-spec (JSON) | http://localhost:8083/v3/api-docs |
| **AsyncAPI** (events) | [`docs/asyncapi.yaml`](docs/asyncapi.yaml) – kan vises i [AsyncAPI Studio](https://studio.asyncapi.com) |
| Metrics (Prometheus) | http://localhost:8083/actuator/prometheus |
| Health | http://localhost:8083/actuator/health (`/liveness`, `/readiness` til Kubernetes) |

## Kør lokalt
Hele systemet: `docker compose up --build -d` i roden af repoet. Kun booking-service fra IntelliJ:
- Postgres med databasen `bookings_db` (postgres/postgres – kan overskrives med `DB_USER`/`DB_PASSWORD`).
  Tabellerne oprettes af **Flyway** (`src/main/resources/db/migration`), ikke af Hibernate.
- RabbitMQ på 5672 (guest/guest): `docker run -d --name rabbitmq -p 5672:5672 -p 15672:15672 rabbitmq:3-management`.
  Booking opretter selv exchange, køer og dead-letter-kø ved opstart.
- Catalog-Service kørende (gRPC på 9090), ellers svarer booking-endpoints 503.

| Variabel | Standard | |
|---|---|---|
| `DB_HOST` / `DB_PORT` / `DB_NAME` | localhost / 5432 / bookings_db | |
| `RABBITMQ_HOST` / `RABBITMQ_PORT` | localhost / 5672 | |
| `CATALOG_GRPC_HOST` / `CATALOG_GRPC_PORT` | localhost / 9090 | |
| `CATALOG_CACHE_TTL` | 30s | Hvor længe forestillingsdata fra Catalog caches |
| `BOOKING_HOLD_MINUTES` | 15 | Hvor længe sæderne holdes, mens kunden betaler (gruppen skal vælge 15 eller 30) |
| `LOGGING_STRUCTURED_FORMAT_CONSOLE` | – | Sæt til `ecs` for JSON-logs (fx til Loki/ELK) |

## REST API – version 1
Alle stier ligger under **`/api/v1/bookings`**. En ændring, der ikke er bagudkompatibel, får en ny sti
(`/api/v2/...`), mens v1 kører videre en periode. `X-User-Id` (UUID) og `X-User-Role` sættes af gatewayen
(som fjerner dem, hvis klienten selv sender dem). Uden gateway sender du dem selv.

| Metode | Sti | Beskrivelse |
|---|---|---|
| POST | `/api/v1/bookings` | `{"showtimeId":"...","seats":[{"row":"F","number":7}]}` → 201, status `PENDING_PAYMENT`. Valgfri header `Idempotency-Key` |
| GET | `/api/v1/bookings/me` | Mine bookinger |
| GET | `/api/v1/bookings/{id}` | Én booking (ejeren eller ADMIN) |
| POST | `/api/v1/bookings/{id}/cancel` | Kunden annullerer (refunderes hvis betalt). Idempotent |
| GET | `/api/v1/bookings?status=&limit=` | Alle bookinger – kræver `X-User-Role: ADMIN` |
| GET | `/api/v1/bookings/showtimes/{showtimeId}/seats` | Sædekort fra Catalog med optagede sæder markeret (offentligt) |

Sædetype og pris kommer fra Catalogs prisliste pr. sædetype – aldrig fra klienten. Beløb er i øre.

Fejl: 400 ugyldigt sæde/request · 401 mangler `X-User-Id` · 403 kræver ADMIN · 404 ukendt booking/forestilling
(også andres bookinger) · 409 sædet er optaget, forestillingen er startet/aflyst, eller `Idempotency-Key` er
brugt til en anden request · 503 Catalog er nede (timeout 2 s + circuit breaker).

### Idempotente requests
- **Oprettelse:** Klienten sender `Idempotency-Key: <uuid>` (laves én gang pr. klik på "Book"). Sendes samme
  request igen med samme nøgle (dobbeltklik, netværksfejl, retry), returneres den booking, der allerede blev
  oprettet, med headeren `Idempotent-Replayed: true` – der oprettes ikke en ny, og der sendes ikke et nyt
  `booking.created`. Nøglen er unik pr. bruger (unikt indeks `(user_id, idempotency_key)`), så to samtidige
  requests med samme nøgle giver også kun én booking. Samme nøgle med andre sæder → 409.
- **Annullering:** En booking, kunden allerede har annulleret, returneres igen med 200 (intet nyt event).
- **Events:** Indkommende events er idempotente via `processed_events` (se nedenfor).

## Status
`PENDING_PAYMENT` → `CONFIRMED` (payment.completed) · `CANCELLED` (kunden / payment.failed) ·
`EXPIRED` (ikke betalt inden `expires_at`, udløbsjobbet kører hvert minut).

**Udløb kan aldrig annullere en bekræftet booking:** Jobbet finder kun `PENDING_PAYMENT`-bookinger med
`expires_at < now`, og `expire()` henter bookingen igen og tjekker status inde i transaktionen. Rammer
payment.completed og jobbet samme booking på samme tid, får den ene en optimistic-lock-fejl (`@Version`) i
stedet for at overskrive den anden. Entiteten tillader kun `confirm()`/`expire()` fra `PENDING_PAYMENT`.

Dobbeltbooking forhindres af det partielle unikke indeks
`(showtime_id, seat_row, seat_number) WHERE NOT released` på `booking_seats`. Annullerede/udløbne sæder
markeres `released` og bliver liggende som historik (intet slettes).

## Caching
Forestillingsdata fra Catalog (sal, sæder, priser, starttid) caches i 30 sekunder (Caffeine, cache
`showtimes`), så mange kunder, der kigger på samme sædekort, ikke hver især kalder Catalog. Hvilke sæder der er
**optaget**, caches aldrig – det kommer fra Bookings egen database. Fejl caches ikke. Ulempe: en prisændring i
Catalog slår først igennem efter op til 30 sekunder.

## Logging og monitoring
- Hver loglinje har `correlationId` = bookingId (fx `INFO [booking-service,9f6c2a1e-…]`), samme værdi som
  `correlationId` i event-envelopen, så én booking kan følges gennem alle services' logs. Sendes headeren
  `X-Correlation-Id`, bruges den, indtil bookingen kendes.
- correlationId sendes også med i gRPC-kaldet til Catalog som metadata `x-correlation-id`
  (`CorrelationIdClientInterceptor`), så kaldet kan følges i begge services' logs.
- Prometheus-metrics på `/actuator/prometheus` (HTTP-kald, JVM, database-pool, RabbitMQ) med tagget
  `application=booking-service`, plus forretningsmetrikker (`BookingMetrics`):
  - `bioflix_bookings{status=...}` – antal bookinger pr. status, talt i databasen (samme værdi i alle pods –
    brug `max` i Grafana)
  - `bioflix_outbox_pending` – events i outboxen, som RabbitMQ endnu ikke har bekræftet (stiger, hvis RabbitMQ er nede)

## Events (`cinema.events`, envelope `{eventId, type, version, occurredAt, producer, correlationId, data}`)
Fuld beskrivelse med schemas: [`docs/asyncapi.yaml`](docs/asyncapi.yaml). Publiceres via **outbox**
(`outbox_events` + `OutboxRelay`), correlationId = bookingId:

| Event | data |
|---|---|
| `booking.created` | bookingId, userId, showtimeId, amount, currency, seats[], expiresAt |
| `booking.confirmed` | bookingId, userId, showtimeId, movieTitle, hallName, startsAt, seats[] (+ totalAmount, currency) |
| `booking.cancelled` | bookingId, userId, reason (USER / PAYMENT_FAILED / EXPIRED / SHOWTIME_CANCELLED), wasPaid (+ movieTitle, startsAt) |

`seats[]`: `{"row":"F","number":7,"type":"STANDARD","price":13500}`

Lytter på kø `booking-service.payment-events` (idempotent via `processed_events`, dead-letter i
`booking-service.dead-letter` efter 1 forsøg + 4 genforsøg):
- `payment.completed` → `CONFIRMED` + booking.confirmed. Kommer betalingen efter `expires_at`, bekræftes
  bookingen ikke: den bliver `EXPIRED`, og der sendes booking.cancelled med `wasPaid: true`, så Payment refunderer.
- `payment.failed` → `CANCELLED` (PAYMENT_FAILED), sæderne frigives.

## Database-versionering
Flyway-migrationer i `src/main/resources/db/migration` (`V1__init.sql`, `V2__idempotency_key.sql`, …). En
ændring af skemaet er altid en ny migration – en migration, der er kørt, rettes aldrig.

## Tests
`mvn verify` – unit-tests, `@WebMvcTest` (REST, sikkerhed: 401/403, idempotency) og en integrationstest med
Postgres og RabbitMQ i Testcontainers (kræver Docker Desktop).

## CI
`.github/workflows/booking-service.yml` i roden af repoet kører testene og pusher
`<DOCKERHUB_USERNAME>/booking-service:latest` til Docker Hub på `main`.

## Kubernetes (Docker Desktop)
| Fil | Indhold |
|---|---|
| `kubernetes/booking-service/deployment.yaml` | 2 pods, probes (`/actuator/health/readiness` og `/liveness`), Prometheus-annotationer, JSON-logs |
| `kubernetes/booking-service/service.yaml` | **ClusterIP** på 8083 – kun gatewayen må kunne nå servicen |
| `kubernetes/booking-service/hpa.yaml` | Autoscaling 2–5 pods ved CPU over 70 % (kræver metrics-server) |
| `kubernetes/booking-service/secret.yaml` | DB-brugernavn og -kode (`booking-service-secret`) |
| `kubernetes/booking-postgres/` | Postgres 17 med en PersistentVolumeClaim på 1 Gi |

Flere pods er sikre: outbox-relayet bruger `FOR UPDATE SKIP LOCKED`, consumerne er idempotente (`processed_events`),
og kører udløbsjobbet i flere pods på samme tid, tjekker `expire()` status i transaktionen, og `@Version` stopper
to pods i at ændre samme booking. Cachen er pr. pod (30 s), så det gør ikke noget, at to pods har hver sin.

Imaget er `<DOCKERHUB_USERNAME>/booking-service:latest` fra CI – ret `image:` i deployment.yaml, hvis kontoen ikke
er `umairtafail`. Forventer, at `rabbitmq` og `catalog-service` allerede kører i klusteret.
```
kubectl apply -R -f kubernetes
kubectl get pods,hpa
kubectl logs deploy/booking-service
```
