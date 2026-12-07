# BioFlix

A cinema system built as microservices. Each service lives in its own folder with its own README, Dockerfile and
pipeline in `.github/workflows/`.

| Service | Port (internal) | Database |
|---|---|---|
| gateway-service | 8080 (the only public one) | – |
| user-service | 8081 | PostgreSQL `users_db` |
| catalog-service | 8082 (+ gRPC 9090) | MongoDB `catalog_db` |
| booking-service | 8083 | PostgreSQL `bookings_db` |
| payment-service | 8084 | PostgreSQL `payments_db` |
| ticket-service | 8085 | MongoDB `tickets_db` |
| notification-service | 8086 | PostgreSQL `notifications_db` |
| email-function (serverless) | – (KEDA ScaledJob, only runs when there are e-mails) | – |

All services share one RabbitMQ (topic exchange `cinema.events`).

## Run the whole system

Only Docker is needed.

```bash
java StartBioFlix.java          # builds and starts everything, waits until the gateway answers
# or
docker compose up --build -d
```

`StartBioFlix.java` also has `status`, `logs <service>`, `stop` and `reset` (see the comment at the top of the file).

| What | URL |
|---|---|
| API (through the gateway) | http://localhost:8090 |
| RabbitMQ UI | http://localhost:15672 (guest / guest) |
| Mailpit (all e-mails) | http://localhost:8025 |
| Grafana (metrics + logs, no login) | http://localhost:3001 |
| Prometheus | http://localhost:9091 |
| Frontend | `cd bioflix-frontend && npm run dev` → http://localhost:5173 |

Only the gateway and the tools above have a port on your machine. The services and databases can only be reached
inside the Docker network. That is why a client cannot set `X-User-Id` / `X-User-Role` itself: every call goes
through the gateway, which removes them and sets the correct ones based on user-service.

If a port is taken, pick another one (or put the variables in a `.env` file in the repo root):

```bash
GATEWAY_PORT=8095 RABBITMQ_UI_PORT=15673 MAILPIT_UI_PORT=8026 GRAFANA_PORT=3002 PROMETHEUS_PORT=9092 \
docker compose up --build -d
```

Stop: `docker compose down` (data is kept). Start over with empty databases: `docker compose down -v`.
Logs for one service: `docker compose logs -f notification-service`.

If you have already run a service's own `docker-compose.yml` with RabbitMQ, stop it first (`docker compose down`
in that folder). Otherwise two RabbitMQs run, and events do not reach every service.

## Monitoring and logging (development)

`docker compose up` also starts a monitoring stack. Its configuration is in `monitoring/`.

| Tool | What it does |
|---|---|
| **Prometheus** | Scrapes `/actuator/prometheus` (Micrometer) of all 7 services every 15 seconds, and RabbitMQ (`rabbitmq:15692`) |
| **Grafana Alloy** | Reads the logs of every container in the compose project through the Docker socket and sends them to Loki |
| **Loki** | Stores the logs |
| **Grafana** | Shows metrics and logs. Prometheus and Loki are added as data sources automatically, and the dashboard **BioFlix – RabbitMQ** (folder *BioFlix*) is loaded from `monitoring/grafana/provisioning/dashboards/` |

Metrics and logs both carry the label `service` (e.g. `catalog-service`), so they can be matched.

**Check that every service is scraped:** open http://localhost:9091 → *Status → Target health*. All 7 services
should be `UP`. `connection refused` right after startup only means the service has not finished starting yet.
The jobs `rabbitmq` and `rabbitmq-queues` should be `UP` too.

**RabbitMQ dashboard:** Grafana → *Dashboards* → *BioFlix* → **BioFlix – RabbitMQ**. It shows messages waiting and
being processed per queue, the dead-letter queues (should always be 0), consumers per queue, messages per second
(published → routed → delivered → acknowledged), the services' outboxes (`bioflix_outbox_pending`) and bookings /
payments per status. The data comes from RabbitMQ's built-in `rabbitmq_prometheus` plugin (port 15692, on by
default in the image): `/metrics` for broker totals and `/metrics/detailed` for one series per queue.

**Search the logs in Grafana:**

1. Open http://localhost:3001 → **Explore** (left menu).
2. Choose **Loki** as the data source at the top left.
3. Switch the query editor from *Builder* to **Code** and type a query.
4. Run it with the blue refresh button at the top right (or Shift+Enter). **Live** follows new lines in real time.
   If nothing shows up, widen the time range with the clock icon.

| Query | Shows |
|---|---|
| `{service="catalog-service"}` | all log lines of one service |
| `{service=~".+"} \|= "ERROR"` | errors from every service |
| `{service=~".+"} \|= "<correlationId>"` | one request / booking followed across all services |

**Follow one request:** booking-, payment-, ticket- and catalog-service put a `correlationId` in every log line
(for bookings it is the bookingId). A caller can set it with the `X-Correlation-Id` header:

```bash
curl -H "X-Correlation-Id: test-123" http://localhost:8090/api/v1/movies
```

Then search for `{service=~".+"} |= "test-123"` in Grafana.

**Metrics:** in Explore choose **Prometheus**, for example:

| Query | Shows |
|---|---|
| `up` | 1 = the service is scraped, 0 = it is down |
| `rate(http_server_requests_seconds_count[1m])` | HTTP requests per second per service |
| `jvm_memory_used_bytes{area="heap"}` | heap memory per service |
| `bioflix_outbox_pending` | events in user-service's outbox not yet confirmed by RabbitMQ |

This stack is for development only. Kubernetes needs its own monitoring (see below).

## Dev mode

By default the system runs without external accounts:

- **Login:** user-service issues test tokens on `POST /api/v1/dev/token` (profile `dev`).
  Users with the e-mail `admin@bioflix.local` become `ADMIN`.
- **Payment:** payment-service does not call Stripe (`STRIPE_ENABLED=false`). Use
  `POST /api/v1/payments/dev/{bookingId}/succeed` or `/fail` instead.
- **E-mail:** everything ends up in Mailpit.

Real Auth0 and Stripe (test mode):

```bash
USER_PROFILE= AUTH0_DOMAIN=<tenant>.eu.auth0.com AUTH0_AUDIENCE=https://api.cinema.local \
STRIPE_ENABLED=true STRIPE_SECRET_KEY=sk_test_... STRIPE_WEBHOOK_SECRET=whsec_... \
docker compose up --build -d
```

## Kubernetes

Each service has its own manifests in `<Service>-main/kubernetes/` (same layout as catalog-service): one folder for
the service (Deployment, Service, possibly a Secret and a HorizontalPodAutoscaler) and one for its own database.

| Service | Folders |
|---|---|
| catalog-service | `catalog-service/`, `mongo/` |
| booking-service | `booking-service/`, `booking-postgres/` |
| payment-service | `payment-service/`, `payment-postgres/` |
| ticket-service | `ticket-service/`, `ticket-mongo/` |
| user-service | `user-service/`, `user-postgres/` |
| notification-service | `notification-service/`, `notification-postgres/` |
| gateway-service | `gateway-service/` (NodePort 30080 – the only service reachable from outside) |
| email-function | `Email-Function/kubernetes/scaledjob.yaml` (KEDA ScaledJob) |

Like catalog-service, each service's pipeline pushes its image to the owner's own Docker Hub account (secrets
`DOCKERHUB_USERNAME_<NAME>` / `DOCKERHUB_TOKEN_<NAME>`), and the Deployment pulls `<account>/<service>:latest` from
there. Each service's README describes `kubectl apply -R -f kubernetes` and `kubectl rollout restart`.

**Shared infrastructure** (RabbitMQ and Mailpit) is in `infrastructure/kubernetes/` and must be applied **before** the
services, otherwise the services that use RabbitMQ cannot connect. The monitoring stack is in `monitoring/kubernetes/`
(see below).

**Deploy everything with one command** – `DeployBioFlix.java` in the repo root does the steps in the right order
(RabbitMQ + Mailpit → all 7 services → KEDA + email-function → monitoring), waits until every service is ready and prints the addresses.
The images are pulled from Docker Hub (what CI pushed), so this tests the deployed version of the system.
Only Docker Desktop with Kubernetes turned on, `kubectl` and Java 17+ are needed. It only ever talks to the
`docker-desktop` cluster.

```bash
java DeployBioFlix.java                # deploy everything and wait (same as "up")
java DeployBioFlix.java status         # pods, autoscalers and addresses
java DeployBioFlix.java logs booking-service
java DeployBioFlix.java stop           # all pods to 0 – data is kept; "up" starts them again
java DeployBioFlix.java reset          # delete everything incl. all databases (asks first)
```

Or step by step by hand:

```bash
kubectl apply -f infrastructure/kubernetes/
kubectl get pods -l app=bioflix           # rabbitmq-0 and mailpit-... should be Running (RabbitMQ needs ~30 s)
```

| What | Where |
|---|---|
| RabbitMQ (AMQP) | `rabbitmq:5672` inside the cluster (`rabbitmq.default.svc.cluster.local:5672` from other namespaces, e.g. KEDA) |
| RabbitMQ management UI | http://localhost:31672 (guest / guest) |
| Mailpit (SMTP) | `mailpit:1025` inside the cluster |
| Mailpit web UI | http://localhost:30825 |

- **RabbitMQ is a StatefulSet** with a 1 Gi PersistentVolumeClaim, not a Deployment: RabbitMQ stores its data under
  its node name (`rabbit@<hostname>`), and a StatefulSet keeps both the hostname (`rabbitmq-0`) and the volume when the
  pod is replaced. Durable queues and persistent messages – e.g. events the outboxes have already handed over –
  survive a restart. The Service is called `rabbitmq` because every service uses `RABBITMQ_HOST=rabbitmq`.
- **Trade-offs of the local setup:** one RabbitMQ node with the default `guest` user, and Mailpit instead of a real mail
  provider. A production cluster would run 3 RabbitMQ nodes with quorum queues (or a managed broker such as Amazon MQ /
  CloudAMQP), keep the credentials in a Secret, and send e-mails through Postmark / SES.
- Remove it again with `kubectl delete -f infrastructure/kubernetes/` (the RabbitMQ volume is kept; delete it with
  `kubectl delete pvc data-rabbitmq-0`).

All services except the gateway are `ClusterIP`, so they can only be reached inside the cluster. Only the gateway
sets `X-User-Id` / `X-User-Role`.

> **Important for every Deployment that uses RabbitMQ:** set `enableServiceLinks: false` in the pod spec.
> Otherwise Kubernetes injects `RABBITMQ_PORT=tcp://<ip>:5672` (because the Service is called `rabbitmq`), and Spring
> fails at startup with `NumberFormatException: For input string: "tcp://..."`.

**Scaling:** user-, catalog-, notification- and gateway-service run with 2 pods and are scaled up to 5 by a
HorizontalPodAutoscaler at 70 % CPU. The HPA needs metrics-server, which Docker Desktop does not have out of the box:

```bash
kubectl apply -f https://github.com/kubernetes-sigs/metrics-server/releases/download/v0.7.2/components.yaml
kubectl patch deployment metrics-server -n kube-system --type=json \
  -p='[{"op":"add","path":"/spec/template/spec/containers/0/args/-","value":"--kubelet-insecure-tls"}]'
kubectl get hpa
```

### Monitoring and logging in Kubernetes

The same tools as in docker compose, as plain manifests in their own namespace `monitoring`:

```bash
kubectl apply -f monitoring/kubernetes/
kubectl get pods -n monitoring        # prometheus, loki, alloy and grafana should be Running
```

| What | URL (Docker Desktop) |
|---|---|
| Grafana (no login) | http://localhost:30300 |
| Prometheus | http://localhost:30091 (*Status → Target health*) |

- **Metrics:** Prometheus uses Kubernetes service discovery. Every service exposes `/actuator/prometheus` (only
  inside the cluster – the gateway has no route to it) and its pods have the annotations `prometheus.io/scrape`,
  `prometheus.io/path` and `prometheus.io/port`. Prometheus keeps only those pods, so new pods – for example from an
  HPA scaling up – are scraped automatically. Each target gets the labels `service`, `namespace` and `pod`.
  RabbitMQ is scraped through its Service (`rabbitmq.default.svc:15692`, jobs `rabbitmq` and `rabbitmq-queues`),
  because it needs two metric paths. The dashboard **BioFlix – RabbitMQ** is in `grafana-dashboards.yaml`.
  After changing the Prometheus config: `kubectl rollout restart deployment/prometheus -n monitoring`.
- **Logs:** Alloy reads the logs of every pod through the Kubernetes API and sends them to Loki, with the labels
  `service`, `namespace`, `pod` and `container`. Pods in `kube-system`, `keda` and `monitoring` are skipped.
  The services log JSON in Kubernetes (`LOGGING_STRUCTURED_FORMAT_CONSOLE=ecs`), so in Grafana the fields can be
  parsed with `| json`, e.g. `{service="catalog-service"} | json`. Follow one booking across services with
  `{namespace="default"} |= "<correlationId>"`.
- **Trade-offs of the local setup:** Prometheus and Loki keep their data in an `emptyDir` (lost when the pod is
  replaced), Grafana has no login, and Alloy runs as one replica reading through the API. A production cluster would
  use PersistentVolumes or object storage for Loki, a DaemonSet for Alloy, and SSO for Grafana – or a managed
  service such as Grafana Cloud.

Remove it again with `kubectl delete -f monitoring/kubernetes/`.

Besides the usual HTTP and JVM metrics there are business metrics:

| Metric | Service | Meaning |
|---|---|---|
| `bioflix_outbox_pending` | user | Events in the outbox not yet confirmed by RabbitMQ (rises if RabbitMQ is down) |
| `bioflix_outbox_published_total{type}` / `bioflix_outbox_publish_failures_total{type}` | user | Sent / failed attempts per event type |
| `bioflix_notifications_total{template,channel,outcome}` | notification | Sent, failed, duplicate and handed-over (`dispatched`) e-mails/SMS per template |
| `bioflix_outbox_pending` | booking, payment | Same as in user-service, for booking- and payment-service's own outbox |
| `bioflix_bookings{status}` | booking | Bookings per status (`PENDING_PAYMENT`, `CONFIRMED`, `CANCELLED`, `EXPIRED`), counted in the database – use `max`, not `sum`, across pods |
| `bioflix_payments{status}` | payment | Payments per status (`PENDING`, `COMPLETED`, `FAILED`, `CANCELLED`, `REFUNDED`), counted in the database |

**Serverless (KEDA):** in the cluster notification-service does not send e-mails itself (`MAIL_DELIVERY=queue`) but
puts them as jobs in `notification-service.email-jobs`. [Email-Function](Email-Function/README.md) runs as a KEDA
`ScaledJob`: 0 pods when the queue is empty, and up to 5 jobs (one per 20 waiting e-mails) that send and stop again.
Requires KEDA in the cluster:

```bash
kubectl apply --server-side -f https://github.com/kedacore/keda/releases/download/v2.21.1/keda-2.21.1.yaml
```

## Try it out

The examples use the default gateway port 8090.

```bash
ANNA=$(curl -s -X POST localhost:8090/api/v1/dev/token -H 'Content-Type: application/json' \
  -d '{"sub":"auth0|anna","email":"anna@example.com","name":"Anna Hansen"}' | jq -r .access_token)
```

| Test | Command | Expected |
|---|---|---|
| Movies without login | `curl localhost:8090/api/v1/movies` | `200`, demo movies |
| Bookings without login | `curl -i localhost:8090/api/bookings/me` | `401` from the gateway |
| Bookings with login | `curl -H "Authorization: Bearer $ANNA" localhost:8090/api/bookings/me` | `200`, `[]` |
| Forged admin | `curl -i -H "Authorization: Bearer $ANNA" -H 'X-User-Role: ADMIN' localhost:8090/api/v1/notifications` | `403` |
| Welcome e-mail | Open Mailpit after the first call with `$ANNA` | WELCOME e-mail to anna@example.com |

See each service's README for more scenarios.

## Automated tests

All tests run in GitHub Actions on every push and pull request to `main`, and a failed test stops the pipeline.
They need Docker (Testcontainers starts Postgres, RabbitMQ and Mailpit).

| Level | Where | Run locally |
|---|---|---|
| Unit | `*/src/test/.../service`, `.../messaging`, `.../auth` | `mvn test` in the service folder |
| Integration (REST, database, RabbitMQ) | `User-Service-main`, `Notification-Service-main`, `Gateway-Service-main`, `Booking-Service-main`, `Payment-Service-main` | `mvn verify` in the service folder |
| System (services together) | `System-Tests`: user ↔ notification (RabbitMQ), booking ↔ catalog (gRPC), booking ↔ payment (saga over RabbitMQ) | `mvn verify` in `System-Tests` |
| End-to-end (frontend in a browser) | `bioflix-frontend/e2e` (Playwright) | `npm run test:e2e` in `bioflix-frontend`, see [e2e/README.md](bioflix-frontend/e2e/README.md) |

`System-Tests` builds the real service images from their Dockerfiles and runs them together. There are three tests,
each run as its own job in `.github/workflows/system-tests.yml`:

- **`UserNotificationCooperationTest` (asynchronous, RabbitMQ):** user-service and notification-service with a
  Postgres each, one RabbitMQ and Mailpit. The test creates, changes and deletes users in user-service and checks
  that notification-service reacts correctly to the events: welcome e-mail, the new e-mail address is used for later
  bookings, no e-mails after deletion, and events written while RabbitMQ is down are delivered afterwards (outbox).
- **`BookingCatalogCooperationTest` (synchronous, gRPC):** booking-service (Postgres, RabbitMQ) and catalog-service
  (MongoDB). The test creates a movie, hall and showtime in catalog over REST and then uses booking-service: the seat
  map, seat types and prices come from catalog over gRPC (the client never sets a price), a showtime catalog does not
  know is 404, a showtime cancelled in catalog cannot be booked, after the movie is deleted in catalog (tombstone)
  the old showtime still resolves in booking, and a correlationId sent to booking as `X-Correlation-Id` appears in
  catalog's log line for the gRPC call (booking forwards it as gRPC metadata `x-correlation-id`).
- **`BookingPaymentSagaTest` (asynchronous saga, RabbitMQ):** booking-service and payment-service with a Postgres
  each, one RabbitMQ, and catalog-service (MongoDB) for the showtime. Payment runs in dev mode, so the test plays
  Stripe. It checks the whole saga: a booking gets a pending payment for the right amount, a successful payment
  confirms it, a failed payment cancels it and releases the seat, cancelling a paid booking refunds the payment
  (compensation), cancelling before payment cancels the payment, and money arriving after that is refunded at once.
  It also checks that both services log the same correlationId (the bookingId) and expose the business metrics.

Run one of them with `mvn verify -Dtest=BookingCatalogCooperationTest` in `System-Tests`. The first run takes a few
minutes because the images have to be built.

Static analysis: SonarCloud (organisation `teodoram24`) runs in each service's pipeline with JaCoCo coverage, and
the pipeline fails if the quality gate is not passed.
