# BioFlix

Biograf-system bygget som mikroservices. Hver service ligger i sin egen mappe med egen README, Dockerfile og
pipeline i `.github/workflows/`.

| Service | Port (internt) | Database |
|---|---|---|
| gateway-service | 8080 (den eneste offentlige) | – |
| user-service | 8081 | PostgreSQL `users_db` |
| catalog-service | 8082 (+ gRPC 9090) | MongoDB `catalog_db` |
| booking-service | 8083 | PostgreSQL `bookings_db` |
| payment-service | 8084 | PostgreSQL `payments_db` |
| ticket-service | 8085 | MongoDB `tickets_db` |
| notification-service | 8086 | PostgreSQL `notifications_db` |
| email-function (serverless) | – (KEDA ScaledJob, kører kun når der er e-mails) | – |

Alle services deler én RabbitMQ (topic exchange `cinema.events`).

## Kør hele systemet

Kræver kun Docker.

```bash
docker compose up --build -d
```

| Hvad | URL |
|---|---|
| API (gennem gatewayen) | http://localhost:8080 |
| RabbitMQ UI | http://localhost:15672 (guest / guest) |
| Mailpit (alle e-mails) | http://localhost:8025 |

Kun gatewayen, RabbitMQ UI og Mailpit har en port på din maskine. Servicene og databaserne kan kun nås inde i
Docker-netværket. Derfor kan en klient ikke selv sætte `X-User-Id` / `X-User-Role`: alle kald går gennem
gatewayen, der fjerner dem og sætter de rigtige ud fra user-service.

Er en port optaget, vælg en anden:

```bash
GATEWAY_PORT=8090 RABBITMQ_UI_PORT=15673 MAILPIT_UI_PORT=8026 docker compose up --build -d
```

Stop: `docker compose down` (data beholdes). Start forfra med tomme databaser: `docker compose down -v`.
Logs for én service: `docker compose logs -f notification-service`.

Har du allerede kørt en services egen `docker-compose.yml` med RabbitMQ, så stop den først
(`docker compose down` i den mappe). Ellers kører der to RabbitMQ’er, og events når ikke frem til alle.

## Dev-mode

Som standard kører systemet uden eksterne konti:

- **Login:** user-service udsteder test-tokens på `POST /api/v1/dev/token` (profilen `dev`).
  Brugere med e-mail `admin@bioflix.local` bliver `ADMIN`.
- **Betaling:** payment-service kalder ikke Stripe (`STRIPE_ENABLED=false`). Brug
  `POST /api/payments/dev/{bookingId}/succeed` eller `/fail` i stedet.
- **E-mail:** alt lander i Mailpit.

Rigtig Auth0 og Stripe (test mode):

```bash
USER_PROFILE= AUTH0_DOMAIN=<tenant>.eu.auth0.com AUTH0_AUDIENCE=https://api.cinema.local \
STRIPE_ENABLED=true STRIPE_SECRET_KEY=sk_test_... STRIPE_WEBHOOK_SECRET=whsec_... \
docker compose up --build -d
```

## Kubernetes

Hver service har sine egne manifester i `<Service>-main/kubernetes/` (samme opbygning som catalog-service):
en mappe til servicen (Deployment, Service, evt. Secret og HorizontalPodAutoscaler) og en til dens egen database.

| Service | Mapper |
|---|---|
| catalog-service | `catalog-service/`, `mongo/` |
| booking-service | `booking-service/`, `booking-postgres/` |
| payment-service | `payment-service/`, `payment-postgres/` |
| ticket-service | `ticket-service/`, `ticket-mongo/` |
| user-service | `user-service/`, `user-postgres/` |
| notification-service | `notification-service/`, `notification-postgres/` |
| gateway-service | `gateway-service/` (NodePort 30080 – den eneste service der kan nås udefra) |
| email-function | `Email-Function/kubernetes/scaledjob.yaml` (KEDA ScaledJob) |

Som catalog-service pusher hver services pipeline sit image til ejerens egen Docker Hub-konto (secrets
`DOCKERHUB_USERNAME_<NAVN>` / `DOCKERHUB_TOKEN_<NAVN>`), og deploymentet henter `<konto>/<service>:latest` derfra.
Hver services README beskriver `kubectl apply -R -f kubernetes` og `kubectl rollout restart`.

**Endnu ikke besluttet i gruppen:** hvor den fælles infrastruktur (RabbitMQ, Mailpit, monitorering) ligger, og et
deploy-script der starter hele systemet lokalt.

Alle services undtagen gatewayen er `ClusterIP`, så de kan kun nås inde i klyngen. Kun gatewayen sætter
`X-User-Id` / `X-User-Role`.

> **Vigtigt for alle Deployments der bruger RabbitMQ:** sæt `enableServiceLinks: false` i pod-spec’en.
> Ellers indsætter Kubernetes `RABBITMQ_PORT=tcp://<ip>:5672` (fordi Servicen hedder `rabbitmq`), og Spring
> fejler ved opstart med `NumberFormatException: For input string: "tcp://..."`.

**Skalering:** user-, notification- og gateway-service kører med 2 pods og skaleres op til 5 af en
HorizontalPodAutoscaler ved 70 % CPU. HPA’en kræver metrics-server, som Docker Desktop ikke har fra start:

```bash
kubectl apply -f https://github.com/kubernetes-sigs/metrics-server/releases/download/v0.7.2/components.yaml
kubectl patch deployment metrics-server -n kube-system --type=json \
  -p='[{"op":"add","path":"/spec/template/spec/containers/0/args/-","value":"--kubelet-insecure-tls"}]'
kubectl get hpa
```

**Monitorering:** hver service eksponerer `/actuator/prometheus` (kun inde i klyngen – gatewayen har ingen rute
dertil) og har annotationen `prometheus.io/scrape: "true"`, så en Prometheus finder dem automatisk. Ud over de
almindelige HTTP- og JVM-metrikker er der forretningsmetrikker:

| Metrik | Service | Betydning |
|---|---|---|
| `bioflix_outbox_pending` | user | Events i outboxen der endnu ikke er bekræftet af RabbitMQ (stiger hvis RabbitMQ er nede) |
| `bioflix_outbox_published_total{type}` / `bioflix_outbox_publish_failures_total{type}` | user | Sendte / fejlede forsøg pr. eventtype |
| `bioflix_notifications_total{template,channel,outcome}` | notification | Sendte, fejlede, dublerede og videregivne (`dispatched`) e-mails/SMS pr. skabelon |

**Serverless (KEDA):** i klyngen sender notification-service ikke selv e-mails (`MAIL_DELIVERY=queue`), men lægger
dem som jobs i `notification-service.email-jobs`. [Email-Function](Email-Function/README.md) kører som en KEDA
`ScaledJob`: 0 pods når køen er tom, og op til 5 jobs (ét pr. 20 ventende mails), der sender og stopper igen.
Kræver KEDA i klyngen:

```bash
kubectl apply --server-side -f https://github.com/kedacore/keda/releases/download/v2.21.1/keda-2.21.1.yaml
```

## Prøv det af

```bash
ANNA=$(curl -s -X POST localhost:8080/api/v1/dev/token -H 'Content-Type: application/json' \
  -d '{"sub":"auth0|anna","email":"anna@example.com","name":"Anna Hansen"}' | jq -r .access_token)
```

| Test | Kommando | Forventet |
|---|---|---|
| Film uden login | `curl localhost:8080/api/v1/movies` | `200`, demo-film |
| Bookinger uden login | `curl -i localhost:8080/api/bookings/me` | `401` fra gatewayen |
| Bookinger med login | `curl -H "Authorization: Bearer $ANNA" localhost:8080/api/bookings/me` | `200`, `[]` |
| Forfalsket admin | `curl -i -H "Authorization: Bearer $ANNA" -H 'X-User-Role: ADMIN' localhost:8080/api/v1/notifications` | `403` |
| Velkomst-mail | Åbn Mailpit efter første kald med `$ANNA` | WELCOME-mail til anna@example.com |

Se hver services README for flere scenarier.

## Automatiske tests

Alle tests kører i GitHub Actions ved hvert push og pull request til `main`, og en fejlet test stopper pipelinen.
De kræver Docker (Testcontainers starter Postgres, RabbitMQ og Mailpit).

| Niveau | Hvor | Kør lokalt |
|---|---|---|
| Unit | `*/src/test/.../service`, `.../messaging`, `.../auth` | `mvn test` i service-mappen |
| Integration (REST, database, RabbitMQ) | `User-Service-main`, `Notification-Service-main`, `Gateway-Service-main` | `mvn verify` i service-mappen |
| System (services sammen) | `System-Tests` | `mvn verify` i `System-Tests` |
| End-to-end (frontend i en browser) | `bioflix-frontend/e2e` (Playwright) | `npm run test:e2e` i `bioflix-frontend`, se [e2e/README.md](bioflix-frontend/e2e/README.md) |

`System-Tests` bygger de rigtige images for user-service og notification-service ud fra deres Dockerfiles og
kører dem sammen med hver sin Postgres, én RabbitMQ og Mailpit. Testen opretter, ændrer og sletter brugere i
user-service og tjekker, at notification-service reagerer korrekt på events: velkomstmail, ny e-mail bruges ved
senere bookinger, ingen mails efter sletning, og events skrevet mens RabbitMQ er nede leveres bagefter (outbox).
Første kørsel tager et par minutter, fordi images skal bygges.

Statisk analyse: SonarCloud (organisation `teodoram24`) kører i hver services pipeline med JaCoCo-coverage, og
pipelinen fejler, hvis quality gate ikke er bestået.
