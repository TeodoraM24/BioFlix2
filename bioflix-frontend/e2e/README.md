# E2E-tests

End-to-end-tests af hele BioFlix gennem denne frontend i en rigtig browser ([Playwright](https://playwright.dev)).
De bruger det samme som en kunde: frontend → gateway → alle services → RabbitMQ → databaser.

| Fil | Hvad testes |
|---|---|
| `tests/login.spec.ts` | Login med e-mail (ny bruger + velkomstmail), quick login som kunde og admin, admin-sider lukket for kunder, omdirigering til login og tilbage, log ud, samme e-mail = samme konto |
| `tests/movies.spec.ts` | Film der vises / kommer snart, filmside med forestillinger, vej til sædekortet, ukendt film |
| `tests/booking.spec.ts` | Reservér sæder → betal → billetter med QR under "Tickets" og "My bookings"; fejlet betaling; annullering før betaling; ubetalt reservation; log ind undervejs uden at miste valget; to kunder om samme sæde |

Konfigurationen ligger i `../playwright.config.ts`.

## Testdata og eget test-miljø

Testene kører **ikke** mod din normale BioFlix. `global-setup.ts` starter en separat kopi af hele systemet fra rodens
`docker-compose.yml` med projektnavnet `bioflix-e2e`, egne porte og egne databaser (`stack.ts`). Din egen stack
(projekt `bioflix`) og en frontend du har kørende på 5173 bliver aldrig brugt eller ændret.

| | Normal stack | Test-stack |
|---|---|---|
| Compose-projekt | `bioflix` | `bioflix-e2e` |
| Gateway | `localhost:8090` | `localhost:18090` |
| RabbitMQ UI / Mailpit | `15672` / `8025` | `25672` / `18025` |
| Frontend | `5173` (din egen `npm run dev`) | `5174` (startes af Playwright) |

I test-stacken opretter `global-setup.ts` via admin-API’et en sal (rækker A–C, sæder 1–6), en film der vises, en
film der kommer snart og en forestilling om to dage. Hver test logger ind med en ny e-mail og booker sine egne sæder,
og testene kører én ad gangen (`workers: 1`).

Bagefter fjerner `global-teardown.ts` hele test-stacken med `docker compose -p bioflix-e2e down -v` – inklusive alle
databaser – så intet af det testene har oprettet, findes nogen steder.

Kræver dev-mode, som er standard i `docker-compose.yml`: dev-login (`POST /api/v1/dev/token`), `admin@bioflix.local`
som admin og betaling uden Stripe (`STRIPE_ENABLED=false`, "Simulate payment"-knapperne).

## Kør lokalt

Kræver kun Docker og Node. I `bioflix-frontend`:

```bash
npm install
npx playwright install chromium   # én gang
npm run test:e2e
```

Første kørsel bygger test-stackens images (et par minutter); derefter genbruges Dockers cache. Hver kørsel starter
stacken (1–2 min) og fjerner den igen.

| Kommando (i `bioflix-frontend`) | |
|---|---|
| `npm run test:e2e:headed` | Se browseren mens testene kører |
| `npm run test:e2e:ui` | Playwrights UI: kør enkelte tests, se hvert skridt |
| `npx playwright test e2e/tests/booking.spec.ts` | Kun én fil |
| `E2E_KEEP_STACK=1 npm run test:e2e` | Lad test-stacken køre bagefter (hurtigere genkørsel, eller kig i den på `localhost:18090`) |
| `docker compose -p bioflix-e2e down -v` | Fjern en test-stack, der er blevet stående (kør fra repo-roden) |
| `npm run test:e2e:report` | HTML-rapporten fra sidste kørsel (med trace, screenshot og video af fejl) |
| `npm run typecheck:e2e` | Typecheck af testene |

Er en af portene optaget, kan de ændres med `E2E_GATEWAY_PORT`, `E2E_RABBITMQ_UI_PORT`, `E2E_MAILPIT_UI_PORT` og
`E2E_FRONTEND_PORT`.

## CI

`.github/workflows/e2e-tests.yml` installerer frontenden og Playwright og kører `npm run test:e2e` ved push og pull
requests til `main` – testene starter selv test-stacken. En fejlet test får pipelinen til at fejle; servicernes logs
vises, og rapporten (trace, screenshots, video) uploades som artifact `playwright-report`.
