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

`System-Tests` bygger de rigtige images for user-service og notification-service ud fra deres Dockerfiles og
kører dem sammen med hver sin Postgres, én RabbitMQ og Mailpit. Testen opretter, ændrer og sletter brugere i
user-service og tjekker, at notification-service reagerer korrekt på events: velkomstmail, ny e-mail bruges ved
senere bookinger, ingen mails efter sletning, og events skrevet mens RabbitMQ er nede leveres bagefter (outbox).
Første kørsel tager et par minutter, fordi images skal bygges.

Statisk analyse: SonarCloud (organisation `teodoram24`) kører i hver services pipeline med JaCoCo-coverage, og
pipelinen fejler, hvis quality gate ikke er bestået.
