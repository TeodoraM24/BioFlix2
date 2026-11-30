# gateway-service

Den eneste offentlige indgang til BioFlix. Gatewayen router requests videre til de andre services og sætter
`X-User-Id` og `X-User-Role`, som booking, payment, ticket, catalog og notification bruger til at afgøre, hvem
der kalder.

Port **8080** · Spring Cloud Gateway (WebFlux) · ingen database · ingen RabbitMQ.

## Hvordan det virker

For hver request:

1. Gatewayen finder ruten ud fra stien (se tabellen nedenfor).
2. **`X-User-Id` og `X-User-Role` fra klienten fjernes altid.** Klienten kan derfor ikke selv sende
   `X-User-Role: ADMIN`.
3. Kræver ruten login, kalder gatewayen `GET user-service/api/v1/auth/validate` med klientens
   `Authorization`-header.
   - **200:** svaret indeholder `userId` og `role`, som sættes som `X-User-Id` / `X-User-Role`, og requesten sendes videre.
   - **4xx** (ugyldigt token, slettet bruger): user-service’s status og besked sendes uændret tilbage til klienten.
     Servicen bag kaldes ikke.
   - **user-service nede eller 5xx:** `503`. Requesten slippes aldrig igennem uden identitet.
4. Mangler `Authorization` på en rute, der kræver login: `401` direkte fra gatewayen.

Det er kun user-service, der validerer selve JWT’en (Auth0 eller dev-token). Gatewayen spørger bare user-service.
Første gang en bruger kalder gennem gatewayen, opretter user-service brugeren og publicerer `user.registered`.

For at det er sikkert, må de andre services **ikke kunne nås udefra**. I compose skal kun gatewayen have
`ports:`, og i Kubernetes er de andre services `ClusterIP`, mens kun gatewayen får Ingress/LoadBalancer.

## Ruter

| Sti | Service | Login |
|---|---|---|
| `/api/v1/users/**`, `/api/v1/auth/**`, `/api/v1/dev/**` | user (8081) | `none`: user-service validerer selv tokenet |
| `GET /api/v1/movies/**`, `/api/v1/halls/**`, `/api/v1/showtimes/**` | catalog (8082) | `optional`: headers sættes kun, hvis der er et token |
| Andre metoder på de samme stier | catalog (8082) | `required`: catalog kræver derefter `ADMIN` |
| `GET /api/bookings/showtimes/{id}/seats` | booking (8083) | `optional`: sædekortet er offentligt |
| `/api/bookings/**` | booking (8083) | `required` |
| `/api/payments/webhook/**` | payment (8084) | `none`: Stripe kalder, beskyttet af `Stripe-Signature` |
| `/api/payments/**` | payment (8084) | `required` |
| `/api/v1/tickets/**` | ticket (8085) | `required` |
| `/api/v1/notifications/**` | notification (8086) | `required` |

Ruterne står i `src/main/resources/application.yml`. `metadata.auth` styrer login-kravet, og mangler den, er
standarden `required`. Gatewayen tjekker ikke roller. Det gør hver service selv (ejer eller `ADMIN`).

## Kør lokalt

Fra IntelliJ: kør `GatewayServiceApplication`. Standard-URL’erne peger på `localhost:8081` … `8086`.

Med Docker (gatewayen i en container, servicene på din maskine):

```bash
docker compose up --build
```

| Variabel | Standard |
|---|---|
| `USER_SERVICE_URL` | `http://localhost:8081` |
| `CATALOG_SERVICE_URL` | `http://localhost:8082` |
| `BOOKING_SERVICE_URL` | `http://localhost:8083` |
| `PAYMENT_SERVICE_URL` | `http://localhost:8084` |
| `TICKET_SERVICE_URL` | `http://localhost:8085` |
| `NOTIFICATION_SERVICE_URL` | `http://localhost:8086` |
| `USER_SERVICE_TIMEOUT` | `3s` |
| `CORS_ALLOWED_ORIGINS` | `http://localhost:5173,http://localhost:3000` |

På macOS kan loggen vise en `ERROR` om `MacOSDnsServerAddressStreamProvider`. Den kan ignoreres, for Netty
falder tilbage til systemets DNS.

## Prøv det af

Start user-service med profilen `dev` (se dens README) og mindst én anden service, fx booking.

```bash
ANNA=$(curl -s -X POST localhost:8080/api/v1/dev/token -H 'Content-Type: application/json' \
  -d '{"sub":"auth0|anna","email":"anna@example.com","name":"Anna Hansen"}' | jq -r .access_token)
```

| Test | Kommando | Forventet |
|---|---|---|
| Uden token | `curl -i localhost:8080/api/bookings/me` | `401` fra gatewayen |
| Ugyldigt token | `curl -i -H 'Authorization: Bearer x' localhost:8080/api/bookings/me` | `401` fra user-service |
| Gyldigt token | `curl -i -H "Authorization: Bearer $ANNA" localhost:8080/api/bookings/me` | `200`, Annas bookinger |
| Forfalsket admin | `curl -i -H 'X-User-Role: ADMIN' -H 'X-User-Id: 00000000-0000-0000-0000-000000000000' -X POST localhost:8080/api/v1/movies` | `401`: headers fjernes, og der mangler token |
| Catalog uden login | `curl -i localhost:8080/api/v1/movies` | `200` |
| user-service stoppet | samme kald som "Gyldigt token" | `503` |

## Kubernetes (lokalt, Docker Desktop)

Manifesterne ligger i `kubernetes/`:

- `gateway-service/` – Deployment (2 pods, health probes, Prometheus-annotationer, JSON-logs), NodePort Service (`http://localhost:30080` – den eneste service der kan nås udefra) og HorizontalPodAutoscaler (2–5 pods ved 70 % CPU)

```bash
kubectl apply -R -f kubernetes
```

Imaget hentes fra Docker Hub (`ottodyva/gateway-serviceatest`), hvor CI-pipelinen pusher det på `main` (tags: commit-SHA
og `latest`). Når et nyt image er pushet, hentes det med:

```bash
kubectl rollout restart deployment/gateway-service
```

Ruterne peger på de andre services’ Service-navne i klyngen (`user-service:8081`, `catalog-service:8082`, …).
