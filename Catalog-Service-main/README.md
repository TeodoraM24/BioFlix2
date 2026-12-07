# catalog-service

Movies, halls and showtimes for BioFlix. The service is **synchronous**: REST through the gateway and gRPC to booking-service. It publishes no events.

| | |
|---|---|
| REST | port **8082**, base path **`/api/v1`** |
| gRPC | port **9090** |
| Database | MongoDB `catalog_db` |
| Stack | Java 21, Spring Boot 4.1, Maven, Spring gRPC, Mongock, Caffeine |

## Getting started

1. Start MongoDB. Locally the service expects port **27018**:
   ```
   docker run -d --name catalog-mongo -p 27018:27017 mongo:7.0
   ```
2. **Run `mvn compile` the first time** – the gRPC classes are generated from `src/main/proto/catalog.proto`.
3. Start `CatalogServiceApplication` (or `mvn spring-boot:run`).

On startup the database migrations run automatically (see [Migrations](#migrations)). On an empty database the indexes are created and demo data is inserted (3 movies, 2 halls, 12 showtimes).

**Demo data only covers 3 days:** the 12 demo showtimes are on the 3 days after the database was created, and the seed never runs again on a database that has data. After that the catalog has no upcoming showtimes. Before a demo, start again with an empty database – `docker compose down -v` (deletes **all** BioFlix databases) or only catalog's: `docker volume rm bioflix_catalog-mongo-data` while the stack is down – then start it again.

| Environment variable | Meaning | Default |
|---|---|---|
| `SPRING_MONGODB_URI` | Full MongoDB URI (used in Kubernetes and CI) | `mongodb://${MONGO_HOST:localhost}:27018/catalog_db` |
| `MONGO_HOST` | Only the host name in the default URI | `localhost` |
| `APP_SEED_DATA` | Insert demo data into an empty database | `true` |
| `CATALOG_CACHE_TTL` | How long movies and halls stay in the in-memory cache | `60s` |

## REST API (`/api/v1`)

Interactive documentation (Swagger UI): <http://localhost:8082/swagger-ui.html> – in development only (IDE, docker compose); it is switched off in Kubernetes, see [Security](#security).
The OpenAPI specification is generated from the code by springdoc and served as JSON at <http://localhost:8082/v3/api-docs> (YAML at `/v3/api-docs.yaml`). To keep a copy in the repository (e.g. for the report), export it from a running service: `curl http://localhost:8082/v3/api-docs.yaml -o docs/catalog-openapi-v1.yaml`.

| Method | Path | Access |
|---|---|---|
| GET | `/api/v1/movies?status=` · `/api/v1/movies/{id}` · `/api/v1/movies/slug/{slug}` | public |
| GET | `/api/v1/movies/{movieId}/showtimes` | public |
| GET | `/api/v1/halls?city=` · `/api/v1/halls/{id}` | public |
| GET | `/api/v1/showtimes/{id}` | public |
| POST · PUT · DELETE | `/api/v1/movies` · `/api/v1/movies/{id}` | **admin** |
| POST | `/api/v1/halls` | **admin** |
| POST | `/api/v1/showtimes` · `/api/v1/showtimes/{id}/cancel` | **admin** |

**Versioning:** all REST paths are under `/api/v1`. Paths without the prefix (for example `/movies`) return 404. `/actuator/health` is outside the version.

**Access:** the gateway sets the headers `X-User-Id` (a UUID) and `X-User-Role`. Admin endpoints require the role `ADMIN` (case-insensitive).
- `X-User-Id` missing or not a UUID: **401**
- Role missing or not `ADMIN`: **403**

**Errors** are always returned as problem details (RFC 9457, `application/problem+json` with `status`, `title` and `detail`) – also the ones Spring MVC raises before a controller runs, so the frontend can read every error the same way (`GlobalExceptionHandler` extends `ResponseEntityExceptionHandler`):
- **400** – the request body fails basic validation (the `detail` names the invalid fields), the body is not valid JSON, or a parameter has a wrong value (e.g. `?status=FOO`)
- **404** – the movie, hall or showtime does not exist
- **409** – conflict: duplicate movie slug, a hall name that already exists in the same cinema, a showtime that overlaps another showtime in the same hall, cancelling a showtime that has already started, deleting a movie that still has an upcoming scheduled showtime, or changing its duration while it has one (the end times of those showtimes would become wrong – cancel them first)
- **405 / 415** – wrong HTTP method or content type
- **422** – a business rule is broken: invalid slug or duration, missing or non-positive prices, or an invalid seat layout (duplicate rows or seats, or a row label that is not 1–2 uppercase letters `A`–`ZZ` – booking-service can only book rows like that)

## gRPC API

Port **9090** (`spring.grpc.server.port`), plaintext inside the Docker network / cluster. Only booking-service calls it; the gateway does not expose it.

**Contract:** [`src/main/proto/catalog.proto`](src/main/proto/catalog.proto), package `bioflix.catalog.grpc`. booking-service has an identical copy in `Booking-Service-main/src/main/proto/catalog.proto` – a change must be made in both. In development the server exposes **gRPC reflection**, so Postman or `grpcurl` can call it without the proto file. In Kubernetes reflection is switched off (see [Security](#security)) – there the client needs the proto file.

### `CatalogService.GetShowtime`

Everything booking-service needs about one showtime in a single call: the showtime, its prices and the full seat map of the hall. Used when the seat map is shown and when a booking is created, so booking always uses catalog's current prices and seat layout.

**Request – `GetShowtimeRequest`**

| Field | Type | Description |
|---|---|---|
| `showtime_id` | string | id of the showtime (MongoDB id) |

**Response – `ShowtimeResponse`**

| # | Field | Type | Description |
|---|---|---|---|
| 1 | `showtime_id` | string | id of the showtime |
| 2 | `movie_id` | string | id of the movie (also returned if the movie has been deleted – tombstone) |
| 3 | `movie_title` | string | movie title |
| 4 | `hall_id` | string | id of the hall |
| 5 | `hall_name` | string | e.g. `Sal 1` |
| 6 | `cinema_name` | string | cinema the hall belongs to |
| 7 | `starts_at` | string | start, ISO-8601 in UTC (e.g. `2026-12-24T18:00:00Z`) |
| 8 | `ends_at` | string | end = start + movie duration + 25 min of ads, ISO-8601 UTC |
| 9 | `format` | string | `TWO_D`, `THREE_D` or `IMAX` |
| 10 | `status` | string | `SCHEDULED` or `CANCELLED` |
| 11 | `currency` | string | always `DKK` |
| 12 | `prices` | map<string, int32> | seat type → price in **øre** (`13500` = 135.00 DKK); one entry per seat type in the hall |
| 13 | `rows` | repeated `SeatRow` | the seat map |

`SeatRow`: `label` (string, e.g. `A`) and `seats` (repeated `Seat`). `Seat`: `number` (int32) and `type` (string: `STANDARD`, `VIP` or `WHEELCHAIR`).

**Status codes**

| gRPC status | When | What booking-service does |
|---|---|---|
| `OK` | the showtime exists – **also when it is cancelled** (`status = CANCELLED`) | shows the seat map / creates the booking; rejects bookings for a cancelled or started showtime |
| `NOT_FOUND` | no showtime with that id – also for an id that cannot exist at all (wrong characters, longer than 64; see `service/Ids`) | 404 ("no such showtime"); not counted as a failure by the circuit breaker |
| `INVALID_ARGUMENT` | safety net only: an `IllegalArgumentException` from catalog; malformed ids are already `NOT_FOUND` | same as `NOT_FOUND` |
| `INTERNAL` | unexpected error in catalog (logged with stack trace) | 503 – catalog unavailable; counts as a failure |
| `UNAVAILABLE` / `DEADLINE_EXCEEDED` | catalog is down or slower than booking's 2 s deadline (raised by gRPC, not by catalog) | 503; after repeated failures booking's circuit breaker stops calling catalog for a while and answers 503 at once |

**Characteristics**

- **Read-only and idempotent:** calling it again with the same id gives the same answer and changes nothing, so the client may safely retry.
- **Cached:** the movie and hall behind a showtime are cached in catalog (60 s), the showtime itself is not – a cancellation is visible to booking immediately. booking-service additionally caches the whole response for 30 s.
- **Versioning:** follow the protobuf rules – only add new fields with new numbers, never change or reuse a field number. Old clients ignore fields they do not know, so adding fields is backwards compatible. A breaking change would need a new service or package version (e.g. `bioflix.catalog.grpc.v2`).

**Try it** – catalog run from the IDE (reflection on):

```bash
grpcurl -plaintext -d '{"showtime_id": "<id>"}' localhost:9090 bioflix.catalog.grpc.CatalogService/GetShowtime
```

In Kubernetes (`kubectl port-forward deploy/catalog-service 9090`) reflection is off, so give grpcurl the proto file:

```bash
grpcurl -plaintext -import-path src/main/proto -proto catalog.proto -d '{"showtime_id": "<id>"}' localhost:9090 bioflix.catalog.grpc.CatalogService/GetShowtime
```

In Postman: *New → gRPC*, URL `localhost:9090`, choose *Use server reflection* (development) or import `src/main/proto/catalog.proto` (Kubernetes), method `GetShowtime`.

## Immutable data (tombstones)

Catalog never removes movies or showtimes, because other services (booking, ticket) keep references to them.

- **Showtimes** are never deleted, only cancelled. `GetShowtime` still returns a cancelled showtime, with `status = CANCELLED`, so booking-service can tell it apart from one that never existed (gRPC `NOT_FOUND`).
- **Movies:** `DELETE /api/v1/movies/{id}` does not remove the document. It sets a tombstone, the timestamp `deletedAt`, and keeps the movie. A deleted movie is left out of all public reads (lists, by id, by slug and its showtime list `GET /movies/{id}/showtimes` → 404) and cannot get new showtimes, but existing showtimes – and `GetShowtime` for bookings made earlier – still show it. Its slug stays reserved, so old links never point to a different movie.
- A movie with an **upcoming scheduled** showtime cannot be deleted (409) – cancel the showtimes first. Past and cancelled showtimes do not block it.
- `deletedAt` is separate from the status `ARCHIVED`: an archived movie is still part of the catalog (e.g. shown as "no longer showing"), a deleted one is gone for clients.

## Design decisions

### Why catalog answers booking synchronously (gRPC) and not through events

Most communication in BioFlix is asynchronous through RabbitMQ. Catalog is the exception: booking-service asks catalog directly over gRPC (`GetShowtime`).

- **Booking needs the current data at the moment of booking.** Price, seat types, seat layout and whether the showtime is cancelled must be correct when the seats are reserved. If booking kept its own copy from events, a price change or a cancellation could arrive after a customer had already booked at the old price.
- **The client never decides the price.** Booking always takes prices and seat types from catalog's answer, never from the request.
- **Catalog does not depend on anyone.** It publishes no events and calls no other service, so a synchronous call to it cannot create a chain of calls.

The coupling this creates is limited in booking-service (`CatalogClient`):

- a **2 s deadline** per call (`app.catalog.timeout`);
- a **circuit breaker** (Resilience4j): if at least half of the last 10 calls failed (counted from 5 calls), booking stops calling catalog for 10 s and answers 503 at once instead of waiting; after that, 2 trial calls decide whether it closes again;
- a **30 s cache** of catalog's answers, so many customers viewing the same seat map cause one call;
- `NOT_FOUND` from catalog is a 404, not an error, and does not count for the circuit breaker.

Trade-off: if catalog is down, new bookings fail with 503. Existing bookings, payments and tickets keep working, because they do not call catalog. The cooperation is tested with the real images in `System-Tests` (`BookingCatalogCooperationTest`).

### CQRS: considered, not implemented

Catalog is very read-heavy – everyone browses movies, showtimes and seat maps, while only admins write, and rarely. That is the classic case for CQRS: a separate model for writes and an optimized read model, for example one pre-built "showtime view" document with movie, hall and seat map, updated on every write.

We chose not to implement it:

- **The read side is already fast enough:** indexes on `slug`, `status + releaseDate`, `movieId + startsAt` and `hallId + startsAt`, plus a 60 s in-memory cache for movies and halls. A showtime lookup is one indexed read plus two (usually cached) lookups.
- **Writes are rare and small**, so scaling them separately brings nothing.
- **A read model has a cost:** two models to keep in sync, and the read side would be *eventually* consistent – a problem for booking, which needs the current price and cancellation status.

If read traffic grew, the steps in order would be:

1. more catalog pods (the HPA already scales between 2 and 5);
2. MongoDB read replicas (secondaries) for the public lists;
3. only then a real CQRS read model, e.g. a denormalized `showtime_views` collection updated when a movie, hall or showtime changes.

### Idempotency

Catalog's operations can be repeated safely:

| Operation | Repeated with the same input | Why it is safe |
|---|---|---|
| `PUT /movies/{id}` | same result | the movie is replaced with the same values |
| `POST /showtimes/{id}/cancel` | 200, still `CANCELLED` | an already cancelled showtime is returned unchanged (a showtime that has already started cannot be cancelled: 409) |
| `DELETE /movies/{id}` | first 204, then 404 | the tombstone is set once and not changed again – the state is the same after both calls |
| `POST /movies` | second call: 409 | the unique `slug` index stops a duplicate movie |
| `POST /showtimes` | second call: 409 | the hall-overlap check stops a duplicate showtime at the same time in the same hall |
| `POST /halls` | second call: 409 | a hall name is unique within a cinema (unique index, migration V003) |
| gRPC `GetShowtime` | same answer | read-only, so booking may retry it |

The `POST` endpoints are protected against duplicates by natural keys (movie slug, cinema + hall name, hall + time) instead of an `Idempotency-Key` header. booking-service, where a double click costs a customer money, uses a real `Idempotency-Key`.

### Known limitation: simultaneous showtime creation

Creating a showtime checks for overlaps in the hall and then saves – two separate steps. Two requests for the same hall at exactly the same moment (e.g. a double click, or two admins) could both pass the check and double-book the hall. With one admin this is very unlikely, and the result is visible and can be fixed by cancelling one of the showtimes, so we accept it.

In a system with many admins we would make the check and the save one step per hall: a short **lock per hall stored in MongoDB** – one document per hall, taken and released atomically, with an expiry so a crashed pod cannot block a hall. That works across all catalog pods, unlike a Java lock (`synchronized`), which only protects one pod, or a MongoDB transaction, which needs a replica set and does not stop two different inserts from overlapping.

## Security

- **Network access** (Kubernetes): NetworkPolicies allow only the gateway, booking-service and Prometheus to reach catalog, and only catalog to reach its MongoDB – the `X-User-*` headers are only trustworthy because nobody else can send them.
- **Admin endpoints** (`@AdminOnly`) need the headers `X-User-Id` (a UUID) and `X-User-Role: ADMIN`. They are set by the API gateway after it has validated the token; the gateway removes any `X-User-*` headers a client sends itself. Missing or invalid id → 401, other role → 403 (`AdminAccessTest`).
- **Input limits** (`dto/InputRules`, answered with 400): every text field has a maximum length (e.g. title 200, description 5000), at most 10 genres, at most 50 rows of 100 seats per hall, at most 10,000 kr per seat. Names, titles and other single-line fields may not contain control characters such as line breaks. `posterUrl` must be an `https://` URL, so no `javascript:` or `data:` links can be stored for the frontend to render.
- **Ids and slugs** from the URL or from gRPC must consist of letters, digits, `-` and `_` (max 64). Anything else is a 404 at once (`service/Ids`): it never reaches MongoDB and is not repeated in the error message or the log.
- **No forged log lines:** the exception handler replaces control characters in the messages it logs, gRPC trims line breaks from the showtime id, and the request filter only accepts safe `X-Correlation-Id` values. In Kubernetes the logs are JSON, which escapes them as well.
- **Vulnerable dependencies:** SonarCloud checks our own code; **Dependabot** (`.github/dependabot.yml` in the repo root) checks the code we did not write. Every Monday it looks for newer versions of the libraries in `pom.xml` and of the base images in the `Dockerfile` and opens a pull request (minor and patch updates grouped into one), which the normal pipeline tests before it is merged. Alerts for known vulnerabilities (CVEs) are enabled in the repository settings under *Security → Dependabot alerts*.
- **No API map in production:** Swagger UI, the OpenAPI document (`/v3/api-docs`) and gRPC reflection are on in development (IDE, docker compose, CI) but **switched off in Kubernetes** with environment variables in `deployment.yaml` (`SPRINGDOC_SWAGGER_UI_ENABLED`, `SPRINGDOC_API_DOCS_ENABLED`, `SPRING_GRPC_SERVER_REFLECTION_ENABLED` = `false`). They list every endpoint and gRPC method – including the admin endpoints and the headers they expect – which helps developers but is free reconnaissance for an attacker. The gateway does not route these paths and gRPC is internal only, so this is an extra layer (defence in depth), not the only one. The API stays documented for the team in this README, in `src/main/proto/catalog.proto` and in the OpenAPI export from a development instance (`docs/`).
- **MongoDB queries** are Spring Data derived queries or `@Query` with bound parameters, so request values are never interpreted as query operators.
- **Container and pod hardening:** the image runs as a non-root user (`Dockerfile`). In Kubernetes the pod also runs with a fixed unprivileged UID (`runAsNonRoot`), the default seccomp profile, no privilege escalation, no Linux capabilities and a **read-only file system** (only an `emptyDir` on `/tmp` is writable for Java/Tomcat). If someone found a way to run code in the container, they could not become root, install tools or change the application. A CPU limit (1 core) stops a runaway pod from slowing down the other services on the node.
- **MongoDB credentials (conscious trade-off):** in the local cluster and in docker-compose, catalog's MongoDB runs without authentication. It is only reachable inside the cluster (`ClusterIP`), only catalog-service may connect according to its NetworkPolicy, and it only holds demo catalog data – no personal or payment data. Locally the NetworkPolicy is not enforced, so this is acceptable for a demo only. In a production deployment we would add defence in depth:
  - a dedicated database user with only `readWrite` on `catalog_db` (least privilege);
  - the credentials in a Kubernetes `Secret` (or a cloud secret manager such as Azure Key Vault / AWS Secrets Manager), injected as `SPRING_MONGODB_URI` – never in the image or in Git;
  - TLS for the connection, or a managed database (e.g. MongoDB Atlas) with authentication, encryption, backups and network access rules built in;
  - a network plugin that actually enforces the NetworkPolicies.
- **The MongoDB pod** has CPU and memory requests and limits, but is **not hardened** with a `securityContext` like the catalog pod. The official `mongo` image starts as root and then switches to its own `mongodb` user, and the existing data volume belongs to root – forcing a non-root user and a read-only file system could stop the database from starting and would need a fresh volume. In production we would use a managed database (e.g. MongoDB Atlas), or run MongoDB as a hardened `StatefulSet` (fixed non-root user with `fsGroup` on the volume, read-only root file system with writable data and temp volumes, no capabilities).

## Events

None. In the architecture diagram Catalog is synchronous only: it publishes no events and has no outbox.

## Logging

Logging uses SLF4J. A filter (`RequestContextFilter`) gives every REST request a `correlationId` and, when the gateway sent a valid UUID in `X-User-Id`, a `userId`. Both are added to every log line of that request. The header and the MDC key are the same as in booking- and payment-service, so one id can be searched for across all services in Loki/Grafana.

- `X-Correlation-Id` from the caller is reused if it only contains letters, digits, `.`, `_` and `-` (max 64 characters). Otherwise a new UUID is generated. The id is returned in the `X-Correlation-Id` response header.
- One access line is logged per request (method, path, status, time). `/actuator` calls from the Kubernetes probes are not logged.
- Admin actions are logged at INFO (movie created, updated, deleted; hall created; showtime created, cancelled).
- Client errors (4xx) are logged as one WARN line without a stack trace. Unexpected errors are logged with a stack trace.
- gRPC calls log the result of `GetShowtime` (including `CANCELLED` and `NOT_FOUND`) with the caller's correlationId. Booking-service sends it as gRPC metadata `x-correlation-id`, and `CorrelationIdServerInterceptor` uses it if it passes the same check as the HTTP header; otherwise a new id (`grpc-...`) is generated. That way, one booking can be followed in the logs of both booking and catalog. Failures that become `INTERNAL` are logged with the stack trace.
- Header values are only used if they match a strict pattern, so a caller cannot forge log lines.

In Kubernetes the logs are written as JSON, one object per line, with `correlationId` and `userId` as separate fields. This is switched on with the environment variable `LOGGING_STRUCTURED_FORMAT_CONSOLE=ecs` in the Deployment. Locally the logs stay plain text.

```
kubectl logs deploy/catalog-service
```

## Monitoring

Metrics (HTTP, JVM, MongoDB driver, cache) are exposed in Prometheus format on `/actuator/prometheus` (Micrometer). The endpoint is only reachable inside the Docker network / cluster; the gateway has no route to it.

- **docker compose:** the root `docker-compose.yml` starts Prometheus, Loki, Grafana Alloy and Grafana. Prometheus scrapes `catalog-service:8082/actuator/prometheus`, and Alloy sends the container logs to Loki. See the root README.
- **Kubernetes:** the Deployment has the annotations `prometheus.io/scrape`, `prometheus.io/path` and `prometheus.io/port`, so the Prometheus in `monitoring/kubernetes/` (repo root) finds the pods automatically, also when more pods are added. Alloy collects the JSON logs of the pods and sends them to Loki; in Grafana (http://localhost:30300) use `{service="catalog-service"} | json`.

## Caching

Movie and hall lookups used by showtimes are cached in memory (Spring Cache with Caffeine): at most 500 entries per cache, removed after 60 seconds (`CATALOG_CACHE_TTL`). This removes the extra database reads when listing showtimes and in the gRPC call, which then only reads the showtime itself.

- Movies are removed from the cache when they are updated or deleted. Halls cannot be changed after creation.
- Showtimes are **not** cached, so a cancelled showtime is visible to booking-service immediately.
- **Creating** a showtime deliberately reads the movie from the database, not from the cache: its end time is calculated from the movie's duration, and another pod may have changed the duration (or deleted the movie) within the last 60 seconds.
- Each pod has its own cache. With several pods (see the HPA below), another pod can show an old movie for up to 60 seconds after an update. That is accepted on purpose (eventual consistency): movie details rarely change, and a shared cache such as Redis would add another component and a network hop to every lookup. The TTL is kept short to limit the window.

## Migrations

Database changes are managed by **Mongock** (package `bioflix.catalog.migration`). Each migration has an id and an order, runs exactly once, and is recorded in the `mongockChangeLog` collection. Mongock takes a lock in the database, so several pods can start at the same time without running the migrations twice.

| Order | Class | Content |
|---|---|---|
| 001 | `V001CreateIndexes` | unique index on `movies.slug`, plus `status_release`, `movie_start` and `hall_start`. Skips indexes that already exist. |
| 002 | `V002SeedDemoData` | demo data (3 movies, 2 halls, showtimes for the next 3 days, topped up by V004). Only inserted if the catalog is empty **and** `app.seed-data` is `true` (default; env `APP_SEED_DATA`). Set it to `false` for a catalog without demo data. Mongock records the migration as done even when it is skipped, so switching it on later needs an empty database. |
| 003 | `V003UniqueHallNamePerCinema` | unique index `cinema_hall_name` on `halls (cinema.name, name)`: a hall name is unique within a cinema. Skipped with a warning if the database already has duplicates. |
| 004 | `V004RefreshDemoShowtimes` | runs on every start (`runAlways`): adds the demo schedule for the next 3 days where it is missing, so the demo never runs out of upcoming showtimes. Only adds, never in a hall that is already busy at that time. Does nothing when `app.seed-data` is `false` or the demo movies/halls are gone. |

A new change is added as a new class with the next order (`V004_...`) annotated with `@ChangeUnit`. Migrations that have already run are never edited.

## Tests

```
mvn test
```

| Test | Type |
|---|---|
| `CatalogValidationTest` | unit test of the business rules (slug, duration, end time, prices, seat layout, row labels) with equivalence classes and boundary values; the test design is in `docs/catalog-blackbox-tests.xlsx` |
| `RequestValidationTest` | unit test of the request limits (sizes, single-line fields, https poster URL, price limit) and the id check |
| `MovieServiceTest`, `HallServiceTest`, `ShowtimeServiceTest` | unit tests of the services with mocked repositories: error cases (404, 409, 422), the overlap check, price check, cancel, and the tombstones (a cancelled showtime is still readable; a deleted movie is hidden but still found for its showtimes) |
| `CatalogMapperTest` | unit test of the mapping between requests, entities and responses |
| `RequestContextFilterTest` | unit test of the correlation id and user id handling in the log context |
| `CorrelationIdServerInterceptorTest` | unit test of the correlationId from gRPC metadata (used, missing, unsafe) |
| `CachingTest` | checks with a real Spring cache that movie and hall lookups are cached, that update and delete evict a movie, and that a new showtime uses the movie's current duration from the database, not an old cached one |
| `AdminAccessTest` | security test (`@WebMvcTest`): 401/403 on admin endpoints, public read endpoints |
| `ErrorFormatTest` | every error – 404 from the code, broken JSON, `?status=FOO`, validation, wrong method – is an `application/problem+json` problem detail |
| `ApiVersionTest` | `/api/v1/...` works, paths without the prefix return 404 |
| `CatalogMongoTest` | integration test against a real MongoDB (Testcontainers – **Docker must be running**). Also verifies that the migrations create the unique slug index, the boundary values of the overlap rule (13 cases incl. back-to-back showtimes) against the real query, that cancelled showtimes do not block a hall, that a deleted movie stays in the database but is left out of the lists, that only an upcoming scheduled showtime blocks a delete, that a hall name is unique per cinema (migration V003), that `app.seed-data=false` inserts no demo data, that V004 tops up upcoming demo showtimes without duplicates (and does nothing when the seed is off or the demo data is missing), and that the liveness probe does not include MongoDB while the readiness probe does. |
| Postman/Newman | API test of all REST endpoints against a running service |
| `BookingCatalogCooperationTest` (in `System-Tests/`) | system-level cooperation test: the real booking-service and catalog-service images together, booking gets seat map, seat types and prices from catalog over gRPC; covers 404, a cancelled showtime and a deleted movie (tombstone) |

**Postman:** the collection `bioflix-catalog-rest-v1.postman_collection.json` and the environment file `bioflix-local.postman_environment.json` are in `postman/`, together with screenshots of the gRPC calls in Postman (found, unknown and malformed showtime id). The collection covers public reads, 401/403, the admin flow (create, update, cancel, delete) and validation errors. Folder 5 shows the tombstones: a movie with an upcoming showtime cannot be deleted, after cancelling it the movie can, it then returns 404, and its cancelled showtime can still be read.

## CI/CD

GitHub Actions: `.github/workflows/catalog-service.yml` (runs on changes in `Catalog-Service-main/`).

1. **test** – `mvn test` (unit and integration tests).
2. **static-analysis** – `mvn verify` with JaCoCo coverage and SonarCloud. The pipeline fails if the quality gate fails.
3. **api-tests** – starts the service against a MongoDB container and runs the Postman collection with Newman.
4. **build-push-image** – only on `main`: builds the Docker image and pushes it to Docker Hub as `tmil24/catalog-service` (tags: commit SHA and `latest`).

## Kubernetes (local, Docker Desktop)

Manifests are in `kubernetes/`:

- `catalog-service/` – Deployment (2 pods, image from Docker Hub, liveness/readiness probes, `SPRING_MONGODB_URI`, JSON logs, Prometheus annotations, hardened `securityContext` with a read-only file system, CPU and memory limits, `JAVA_TOOL_OPTIONS`, and Swagger/OpenAPI/gRPC reflection switched off), ClusterIP Service (8082 and 9090) and HorizontalPodAutoscaler (2–5 pods at 70 % CPU, needs metrics-server – see the root README)
- `catalog-service/networkpolicy.yaml` – only the gateway (8082), booking-service (9090 gRPC) and Prometheus from the `monitoring` namespace (8082) may reach catalog
- `mongo/` – MongoDB 7.0 with a PersistentVolumeClaim, CPU and memory requests and limits, the Service `catalog-mongo` and a NetworkPolicy so that only catalog-service can reach it

**NetworkPolicies:** catalog trusts the `X-User-*` headers from the gateway, so it must not be reachable by other pods – otherwise any pod could call it as admin. Docker Desktop's default network does **not enforce** NetworkPolicies; the files document the intended access and take effect in a cluster with a policy-aware network plugin (Calico, Cilium or a cloud provider's). Check them with `kubectl get networkpolicy`.

```
kubectl apply -R -f kubernetes
```

**Image versions:** the pipeline pushes every image twice – as `tmil24/catalog-service:<commit SHA>` and as `:latest`. The local Deployment uses `:latest`, so a new version only needs `kubectl rollout restart` and nobody has to edit the file for each release. The downside: you cannot see from the Deployment which version runs, two pods can run different versions if only one is restarted after a push, and `kubectl rollout undo` cannot go back to an older image (it is still `:latest`). A production deployment would therefore pin the commit SHA (`image: tmil24/catalog-service:<sha>`), written into the manifest by the pipeline or a GitOps tool (e.g. Argo CD with an image updater), so every deployment is exact, traceable to a commit and reversible.

After a new image has been pushed to Docker Hub, pull it with:

```
kubectl rollout restart deployment/catalog-service
```

Inside the cluster the gateway calls `catalog-service:8082` and booking-service calls `catalog-service:9090`.

**Health probes:** the readiness probe (`/actuator/health/readiness`) includes MongoDB, the liveness probe (`/actuator/health/liveness`) does not. If MongoDB is down, the pods are only taken out of the Service (no traffic) and come back by themselves when Mongo answers again – they are not restarted, because restarting catalog cannot fix the database and a restart loop would only add load. `/actuator/health` still shows everything for humans and the CI.

**Java memory:** by default Java only uses 25 % of the container's memory for its heap – about 190 MB of the 768Mi limit, leaving the rest of the reserved memory idle. The Deployment sets `JAVA_TOOL_OPTIONS=-XX:MaxRAMPercentage=70`, so the heap can grow to about 540 MB while about 230 MB stay free for everything outside the heap (the JVM itself, threads, gRPC/Netty buffers). Higher values risk the pod being killed by Kubernetes (`OOMKilled`) when heap and non-heap together exceed the limit. Measured heap use with demo data is about 70–90 MB (Grafana: `jvm_memory_used_bytes{area="heap"}`).

**Scaling and gRPC:** gRPC keeps one long-lived HTTP/2 connection, and a ClusterIP Service balances connections, not requests. So each booking pod keeps talking to the same catalog pod, and extra catalog pods mainly take REST traffic from the gateway. Spreading the gRPC calls would need client-side load balancing in booking-service (a headless Service and a `dns:///` target with the `round_robin` policy) or a service mesh.