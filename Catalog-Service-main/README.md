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

| Environment variable | Meaning | Default |
|---|---|---|
| `SPRING_MONGODB_URI` | Full MongoDB URI (used in Kubernetes and CI) | `mongodb://${MONGO_HOST:localhost}:27018/catalog_db` |
| `MONGO_HOST` | Only the host name in the default URI | `localhost` |

## REST API (`/api/v1`)

Interactive documentation (Swagger UI): <http://localhost:8082/swagger-ui.html>
The OpenAPI specification is generated from the code by springdoc and served as JSON at <http://localhost:8082/v3/api-docs> (YAML at `/v3/api-docs.yaml`). An export of it is kept in `docs/catalog-openapi-v1.yaml`.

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

**Errors** are returned as problem details:
- **400** – the request body fails basic validation
- **404** – the movie, hall or showtime does not exist
- **409** – conflict: duplicate movie slug, a showtime that overlaps another showtime in the same hall, or deleting a movie that still has showtimes
- **422** – a business rule is broken: invalid slug or duration, missing or non-positive prices, or an invalid seat layout

## gRPC

`CatalogService.GetShowtime` – called by booking-service. The contract (`src/main/proto/catalog.proto`) must be identical in the booking repository. The service exposes gRPC reflection, so it can be tested in Postman without the proto file.

**Cancelled showtimes (tombstone):** a showtime is never deleted, only cancelled. `GetShowtime` still returns a cancelled showtime, with `status = CANCELLED`, so booking-service can tell it apart from one that never existed (gRPC `NOT_FOUND`). For the same reason a movie that still has showtimes cannot be deleted (REST 409).

## Events

None. In the architecture diagram Catalog is synchronous only: it publishes no events and has no outbox.

## Logging

Logging uses SLF4J. A filter (`RequestContextFilter`) gives every REST request a `requestId` and, when the gateway sent a valid UUID in `X-User-Id`, a `userId`. Both are added to every log line of that request.

- `X-Request-Id` from the gateway is reused if it only contains letters, digits, `.`, `_` and `-` (max 64 characters). Otherwise a new UUID is generated. The id is returned in the `X-Request-Id` response header.
- One access line is logged per request (method, path, status, time). `/actuator` calls from the Kubernetes probes are not logged.
- Admin actions are logged at INFO (movie created, updated, deleted; hall created; showtime created, cancelled).
- Client errors (4xx) are logged as one WARN line without a stack trace. Unexpected errors are logged with a stack trace.
- gRPC calls log the result of `GetShowtime` (including `CANCELLED` and `NOT_FOUND`) with their own request id. Failures that become `INTERNAL` are logged with the stack trace.
- Header values are only used if they match a strict pattern, so a caller cannot forge log lines.

In Kubernetes the logs are written as JSON, one object per line, with `requestId` and `userId` as separate fields. This is switched on with the environment variable `LOGGING_STRUCTURED_FORMAT_CONSOLE=ecs` in the Deployment. Locally the logs stay plain text.

```
kubectl logs deploy/catalog-service
```

## Caching

Movie and hall lookups used by showtimes are cached in memory (Spring Cache with Caffeine): at most 500 entries per cache, removed after 5 minutes. This removes the extra database reads when listing showtimes and in the gRPC call, which then only reads the showtime itself.

- Movies are removed from the cache when they are updated or deleted. Halls cannot be changed after creation.
- Showtimes are **not** cached, so a cancelled showtime is visible to booking-service immediately.
- Each pod has its own cache. With several pods, another pod can show an old movie for up to 5 minutes after an update.

## Migrations

Database changes are managed by **Mongock** (package `bioflix.catalog.migration`). Each migration has an id and an order, runs exactly once, and is recorded in the `mongockChangeLog` collection. Mongock takes a lock in the database, so several pods can start at the same time without running the migrations twice.

| Order | Class | Content |
|---|---|---|
| 001 | `V001_CreateIndexes` | unique index on `movies.slug`, plus `status_release`, `movie_start` and `hall_start`. Skips indexes that already exist. |
| 002 | `V002_SeedDemoData` | demo data. Only inserted if the catalog is empty. |

A new change is added as a new class with the next order (`V003_...`) annotated with `@ChangeUnit`. Migrations that have already run are never edited.

## Tests

```
mvn test
```

| Test | Type |
|---|---|
| `CatalogValidationTest` | unit test of the validation rules (slug, duration, overlap, prices, seat layout) |
| `MovieServiceTest`, `HallServiceTest`, `ShowtimeServiceTest` | unit tests of the services with mocked repositories: error cases (404, 409, 422), the overlap check, price check, cancel, and the tombstone (a cancelled showtime is still readable) |
| `CatalogMapperTest` | unit test of the mapping between requests, entities and responses |
| `RequestContextFilterTest` | unit test of the request id and user id handling in the log context |
| `CachingTest` | checks that movie and hall lookups are cached and that update and delete evict a movie |
| `AdminAccessTest` | security test (`@WebMvcTest`): 401/403 on admin endpoints, public read endpoints |
| `ApiVersionTest` | `/api/v1/...` works, paths without the prefix return 404 |
| `CatalogMongoTest` | integration test against a real MongoDB (Testcontainers – **Docker must be running**). Also verifies that the migrations create the unique slug index. |
| Postman/Newman | API test of all REST endpoints against a running service |

**Postman:** the collection `bioflix-catalog-rest-v1.postman_collection.json` and the environment file `bioflix-local.postman_environment.json` are in `src/main/java/bioflix/catalog/postman/`. The collection covers public reads, 401/403, the admin flow (create, update, cancel, delete) and validation errors.

## CI/CD

GitHub Actions: `.github/workflows/catalog-service.yml` (runs on changes in `Catalog-Service-main/`).

1. **test** – `mvn test` (unit and integration tests).
2. **static-analysis** – `mvn verify` with JaCoCo coverage and SonarCloud. The pipeline fails if the quality gate fails.
3. **api-tests** – starts the service against a MongoDB container and runs the Postman collection with Newman.
4. **build-push-image** – only on `main`: builds the Docker image and pushes it to Docker Hub as `tmil24/catalog-service` (tags: commit SHA and `latest`).

## Kubernetes (local, Docker Desktop)

Manifests are in `kubernetes/`:

- `catalog-service/` – Deployment (image from Docker Hub, health probes, `SPRING_MONGODB_URI`, `LOGGING_STRUCTURED_FORMAT_CONSOLE`) and ClusterIP Service (8082 and 9090)
- `mongo/` – MongoDB 7.0 with a PersistentVolumeClaim and the Service `catalog-mongo`

```
kubectl apply -R -f kubernetes
```

After a new image has been pushed to Docker Hub, pull it with:

```
kubectl rollout restart deployment/catalog-service
```

Inside the cluster the gateway calls `catalog-service:8082` and booking-service calls `catalog-service:9090`.