# ticket-service

Udsteder billetter (én pr. booket sæde) når en booking bekræftes, og annullerer dem når bookingen annulleres.
Port **8085**, MongoDB `tickets_db`, RabbitMQ (`cinema.events`). Følger datamodellen *Cinema Platform Data Model*.

## Endpoints
Headerne `X-User-Id` (brugerens UUID fra User-servicen, påkrævet) og `X-User-Role` (`CUSTOMER` eller `ADMIN`) sættes af gateway'en.
Brugere ser kun deres egne billetter – andres giver 404. `ADMIN` ser alle.

| Metode | Sti | Beskrivelse |
|---|---|---|
| GET | `/api/v1/tickets/me` | Mine billetter (nyeste forestilling først) |
| GET | `/api/v1/tickets/booking/{bookingId}` | Billetter for en booking |
| GET | `/api/v1/tickets/{id}` | Én billet |
| GET | `/api/v1/tickets/{id}/qr` | QR-kode som PNG (tegnes ud fra `qrToken`) |
| POST | `/api/v1/tickets/scan` | Scanning ved indgangen. Body `{"qrToken":"…","showtimeId":"…"}` (`showtimeId` valgfri). Kun `ADMIN` |

Scanning: ugyldig/forfalsket QR → 400, ikke admin → 403, ukendt billet → 404, billet der er `SCANNED`/`VOID` eller til en anden forestilling → 409.
Billetter oprettes og annulleres **kun** via events – der er ingen REST-endpoint til det.

- **Swagger/OpenAPI:** http://localhost:8085/swagger-ui.html (spec: `/v3/api-docs`).
- **API-versionering:** versionen står i stien (`/api/v1`). En ændring der bryder klienter får en ny controller under `/api/v2`, mens `v1` bliver ved med at virke indtil klienterne er flyttet.

## Billetten
```json
{
  "ticketNumber": "TK-7F3K-92QD",
  "bookingId": "d3c0b5a2-…", "userId": "a91e44f0-…", "showtimeId": "66f…c7",
  "seat": { "row": "F", "number": 7, "type": "STANDARD" },
  "movieTitle": "Dune: Part Two", "hallName": "Sal 3", "startsAt": "2026-10-09T17:30:00Z",
  "qrToken": "eyJhbGciOiJIUzI1NiJ9…",
  "status": "VALID", "issuedAt": "…", "scannedAt": null, "voidedAt": null
}
```
- **Status:** `VALID` → `SCANNED` (ved døren) eller `VALID` → `VOID` (booking annulleret). Scannede billetter røres ikke ved annullering.
- **QR-koden** indeholder `qrToken`: en HS256-signeret token over `{ticketNumber, showtimeId}`. Den kan ikke forfalskes uden hemmeligheden (`TICKET_QR_SECRET`). `qrToken` vises ikke i REST-svarene – kun som billede via `qrUrl` og i `ticket.issued`.
- **Indexes:** `ticketNumber` unik, `{bookingId, seat.row, seat.number}` unik, `{userId, startsAt}`, `{showtimeId, status}`. Oprettes af migrationerne (se *Databasemigrationer*).
- **Genbooking:** en annulleret billet blokerer ikke sædet – en ny booking kan få billet til samme sæde. Det er Booking-servicen der forhindrer dobbeltbooking.

## Databasemigrationer
Databasen versioneres med **Mongock** (`bioflix.ticket.migration`). Ved opstart køres de change units der ikke er kørt endnu, i rækkefølge, og de registreres i `mongockChangeLog`. `mongockLock` sørger for at kun én pod migrerer ad gangen.

| Change unit | Hvad |
|---|---|
| `V001CreateTicketIndexes` | De fire indexes på `tickets` fra datamodellen |
| `V002CreateOutboxIndexes` | `eventId` unik, én event pr. booking, og index til relayets "hvad er ikke sendt?" |

En ny ændring = en ny klasse `V003…` med `@ChangeUnit(order = "003")`. Kørte change units må ikke ændres. Spring's automatiske index-oprettelse er slået fra, så migrationerne er den eneste kilde.

## Events
Beskrevet i **AsyncAPI**: [`docs/asyncapi.yaml`](docs/asyncapi.yaml) (kanaler, beskedformater, producenter og forbrugere). Valideres i CI.

Alle beskeder på topic exchange `cinema.events` bruger samme envelope; routing key = `type`:
```json
{ "eventId": "6b1f0c1e-…", "type": "booking.confirmed", "version": 1, "occurredAt": "2026-10-07T18:42:10Z",
  "producer": "booking-service", "correlationId": "<bookingId>", "data": { … } }
```

| Event | Retning | data |
|---|---|---|
| `booking.confirmed` | lytter (kø `ticket-service.booking.confirmed`) | `bookingId, userId, showtimeId, movieTitle, hallName, startsAt, seats[{row, number, type, price}]` |
| `booking.cancelled` | lytter (kø `ticket-service.booking.cancelled`) | `bookingId, userId, reason, wasPaid` |
| `ticket.issued` | publicerer (én pr. booking) | `bookingId, userId, tickets[{ticketNumber, row, number, qrToken}]` |

Ukendte felter ignoreres. En besked uden gyldig envelope sendes direkte til `ticket-service.dead-letter`; andre fejl prøves 5 gange først.

### Inbox og outbox (MongoDB)
- **`processed_events`** – hvert håndteret `eventId`. Samme event to gange håndteres kun én gang.
- **`outbox_events`** – `ticket.issued` gemmes her først; `OutboxRelay` sender ventende events hvert sekund og sætter `publishedAt` når RabbitMQ har bekræftet dem.

### Afvigelser fra datamodellen (bevidste)
- **Rækkefølgen i inbox.** Modellen siger "indsæt eventId først i samme transaktion". MongoDB har kun transaktioner på et replica set, så `eventId` gemmes *efter* handleren er lykkedes. Går servicen ned midt i, bliver eventet leveret igen og håndteret igen – det er sikkert, fordi indexet pr. booket sæde og "én `ticket.issued` pr. booking" gør handleren idempotent.
- **`cancelled_bookings`** (ekstra collection). `booking.confirmed` og `booking.cancelled` ligger i hver sin kø og kan komme i forkert rækkefølge. Kommer annulleringen først, huskes den her, så en sen bekræftelse ikke udsteder billetter.

## Monitorering og logning
- **Metrics:** `/actuator/prometheus` (Micrometer), tagget med `application="ticket-service"` – bl.a. HTTP-, JVM-, MongoDB- og RabbitMQ-metrics. Podderne har `prometheus.io/*`-annotations, så Prometheus kan finde dem.
- **Health:** `/actuator/health`, og til Kubernetes `/actuator/health/liveness` og `/actuator/health/readiness`.
- **Logs:** mens et event håndteres, har hver loglinje `[corr=<bookingId> event=<eventId>]`. `correlationId` er det samme i alle services, så ét køb kan følges på tværs i log-systemet.

## Kubernetes
Manifester i [`kubernetes/`](kubernetes) – samme opbygning som de andre services:

| Fil | Indhold |
|---|---|
| `ticket-mongo/deployment.yaml`, `service.yaml` | MongoDB 8 med en PVC på 1 Gi (kun intern `ClusterIP`) |
| `ticket-service/deployment.yaml`, `service.yaml` | 2 replicas, liveness/readiness-probes, Prometheus-annotations |
| `ticket-service/hpa.yaml` | Autoskalering 2–5 pods ved 70 % CPU (kræver metrics-server) |
| `ticket-service/secret.yaml` | `TICKET_QR_SECRET` – kun til det lokale cluster |

```bash
kubectl apply -f kubernetes/ticket-mongo -f kubernetes/ticket-service
```
Forudsætter den fælles RabbitMQ (Service `rabbitmq`) fra infrastrukturen. Image'et `tmil24/ticket-service:latest` pushes af CI.

## Kør med Docker Compose
Starter ticket-service, MongoDB og RabbitMQ i containere (bygger image'et ud fra `Dockerfile`):
```bash
docker compose up --build
```
Med demo-billetter:
```bash
SPRING_PROFILES_ACTIVE=seed docker compose up --build
```
Stop med `docker compose down` (tilføj `-v` for også at slette databasen).
Compose bruger portene 8085, 27017, 5672 og 15672 – stop andre MongoDB/RabbitMQ-containere først, hvis de bruger dem.
`TICKET_QR_SECRET` kan sættes i en `.env`-fil ved siden af `docker-compose.yml`.

## Kør lokalt uden Docker for servicen
Servicen skal bruge MongoDB og RabbitMQ:
```bash
docker run -d --name bioflix-rabbitmq -p 5672:5672 -p 15672:15672 rabbitmq:3-management
mvn spring-boot:run
```
Åbn **http://localhost:8085/swagger-ui.html** – her kan du udfylde `X-User-Id`/`X-User-Role` og prøve alle endpoints.
RabbitMQ's admin-side: http://localhost:15672 (guest/guest).

| Env | Default |
|---|---|
| `MONGO_HOST` | `localhost` |
| `RABBITMQ_HOST` / `RABBITMQ_PORT` | `localhost` / `5672` |
| `RABBITMQ_USER` / `RABBITMQ_PASSWORD` | `guest` / `guest` |
| `TICKET_QR_SECRET` | en lokal udviklingsnøgle – **skal sættes** (mindst 32 tegn) uden for udvikling |

## Testdata
Start med profilen `seed` for at lægge demo-billetter i MongoDB (springes over hvis de findes i forvejen; sender ingen events):
```bash
mvn spring-boot:run -Dspring-boot.run.profiles=seed
```
| Booking | Bruger (`X-User-Id`) | Film | Sæder | Status |
|---|---|---|---|---|
| `b0000000-…-000000000001` | `11111111-1111-4111-8111-111111111111` | Dune: Part Two (i morgen) | C7, C8 | `VALID` |
| `b0000000-…-000000000002` | `22222222-2222-4222-8222-222222222222` | Oppenheimer (i går) | A1 | `SCANNED` |
| `b0000000-…-000000000003` | `11111111-1111-4111-8111-111111111111` | Interstellar (om en uge) | F5 | `VOID` |
| `b0000000-…-000000000004` | `33333333-3333-4333-8333-333333333333` | Interstellar (om en uge) | F5, F6 | `VALID` – samme sæde F5 genbooket |

Til scanning: brug fx `X-User-Id: 99999999-9999-4999-8999-999999999999` og `X-User-Role: ADMIN`.

## Tests
Alle tests følger **Arrange / Act / Assert** med en kommentar over hver del.

| Kommando | Kører |
|---|---|
| `mvn test` | Unit tests (`*Test`) – hurtige, ingen Docker |
| `mvn verify` | Unit tests + integrationstesten `TicketFlowIT` (`*IT`), som starter MongoDB og RabbitMQ med Testcontainers – Docker skal køre |

`TicketFlowIT` sender events som rå JSON (præcis som de andre services vil gøre), så den tjekker også event-kontrakten. Den tjekker desuden at migrationerne har kørt, og at `/actuator/prometheus` virker.

**Unit tests efter use case** (`src/test/java/bioflix/ticket/service`): `TicketIssuingTest`, `TicketVoidingTest`, `TicketScanningTest` og `TicketAccessTest` deler opsætningen i `TicketServiceTestBase`. `QrTokenServiceTest`, `TicketNumberGeneratorTest` og `security/CallerTest` tester de små byggeklodser.

**Grænseværdier** (`@ParameterizedTest`):
| Hvad | Grænse |
|---|---|
| QR-hemmelighed | 31 bytes afvises, 32 accepteres (tælles i bytes, ikke tegn) |
| Ticket-nummer-kollisioner | 4 kollisioner → billetten udstedes stadig, 5 → giver op |
| Sæder pr. booking | 1, 2 og 10 sæder giver præcis lige så mange billetter |
| Ugyldige QR-tokens | tom, kun mellemrum, 2 eller 4 dele, forkert header, ikke-base64 signatur |
| Rolle | `ADMIN` i alle skrivemåder er admin; `ADMINS`, `ADMI`, tom og manglende er ikke |
| Scan | tomt `qrToken` → 400; tomt scanner-`showtimeId` springer tjekket over |

**Postman / Newman:** [`postman/`](postman) har en collection med 22 requests (læsning, adgangskontrol, scanning, genbrug af aflyste sæder). Kør den mod en frisk database med seed-data:
```bash
docker compose down -v && SPRING_PROFILES_ACTIVE=seed docker compose up --build -d
npx newman run postman/bioflix-ticket-rest-v1.postman_collection.json -e postman/bioflix-ticket-local.postman_environment.json
```
Scan-requests signerer QR-tokenet i et pre-request script med `qrSecret`, som skal matche `TICKET_QR_SECRET` (dev-standardværdien).

**System-test:** [`System-Tests/.../BookingTicketCooperationTest`](../System-Tests/src/test/java/bioflix/systemtest/BookingTicketCooperationTest.java) starter de rigtige images for booking, payment, catalog og ticket og tjekker at en betalt booking giver billetter (og at QR-tokenet fra `ticket.issued` kan scannes én gang), at en aflysning gør billetterne VOID og sædet kan bookes igen, og at en afvist betaling ikke giver billetter.

**Statisk analyse:** `mvn verify` kører også **SpotBugs** med **FindSecBugs** (sikkerhedsregler) og fejler ved fund. Bevidste undtagelser – hver med en begrundelse – står i [`spotbugs-exclude.xml`](spotbugs-exclude.xml). **JaCoCo** laver en dækningsrapport i `target/site/jacoco`. I pipelinen scannes koden desuden af **SonarCloud** (projekt `teodoram24_ticket-service`), ligesom de andre services – pipelinen fejler hvis quality gate'en ikke er grøn.

## CI/CD
GitHub Actions ([`.github/workflows/ticket-service.yml`](../.github/workflows/ticket-service.yml) i roden af monorepoet) kører når noget i `Ticket-Service-main/` ændres – ved push til `main`, ved pull requests og manuelt:
1. **Tests and static analysis** – `mvn verify`: unit tests, integrationstests, SpotBugs/FindSecBugs og JaCoCo. Rapporterne gemmes som artifact (`ticket-service-reports`).
2. **SonarCloud** – statisk analyse og dækning i SonarCloud (projekt `teodoram24_ticket-service`, secret `SONAR_TOKEN`); fejler hvis quality gate'en ikke er grøn.
3. **Validate AsyncAPI** – validerer `docs/asyncapi.yaml`.
4. **Validate Kubernetes manifests** – kubeconform tjekker `kubernetes/` mod Kubernetes' skemaer.
5. **Postman API tests** – starter servicen med seed-data mod MongoDB og RabbitMQ og kører Postman-collectionen med Newman.
6. **Build and push image** – kun på `main` og kun hvis 1–5 er grønne: bygger image'et og pusher `ticket-service:latest` og `ticket-service:<commit>` til Docker Hub (secrets `DOCKERHUB_USERNAME_TEODORA`/`DOCKERHUB_TOKEN_TEODORA` – samme konto som catalog – så image'et havner på `tmil24/ticket-service`, som Kubernetes-deploymentet henter).

Fejler et trin, fejler pipelinen.
