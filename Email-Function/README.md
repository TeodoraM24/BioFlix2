# email-function

Den serverless del af BioFlix: en lille Java-konsolapp (uden Spring, så den starter hurtigt) der sender e-mails
for notification-service. I Kubernetes kører den som en **KEDA ScaledJob**: der kører ingen pods, så længe der
ikke venter e-mails, og KEDA starter jobs, når der kommer beskeder i køen.

## Flow

```
notification-service ──(e-mail job)──► notification-service.email-jobs ──► email-function (KEDA Job)
        ▲                                                                         │ SMTP
        │                                                                         ▼
        └──────────── notification-service.email-results ◄──(SENT / FAILED)── Mailpit / Postmark / SES
```

1. notification-service (med `MAIL_DELIVERY=queue`) laver sendeloggens række, renderer mailen og lægger den som et
   job i `notification-service.email-jobs`. Rækken får status `DISPATCHED`.
2. KEDA tjekker køens længde hvert 5. sekund. Én function pr. 20 ventende mails, højst 5 på én gang.
3. Hver function tager jobs ét ad gangen, sender over SMTP (3 forsøg med 1s, 2s pause) og lægger resultatet i
   `notification-service.email-results`. Når køen er tom, stopper den (exit 0).
4. notification-service læser resultatet og sætter rækken til `SENT` eller `FAILED`.

## Beskeder

Job (`notification-service.email-jobs`), `content` er base64:
```json
{ "jobId": "<notifications.id>", "to": "anna@example.com", "subject": "Dine billetter – Dune", "body": "Hej Anna, …",
  "attachments": [ { "filename": "billet-T-1.png", "contentType": "image/png", "content": "iVBORw0KGgo…" } ],
  "correlationId": "d3c0…" }
```
Resultat (`notification-service.email-results`), når mailen er sendt:
```json
{ "jobId": "<notifications.id>", "status": "SENT", "providerMessageId": "<…@mailpit>", "attempts": 1 }
```
og når alle forsøg er brugt:
```json
{ "jobId": "<notifications.id>", "status": "FAILED", "error": "Connection refused", "attempts": 3 }
```

## Fejl
| Situation | Hvad sker der |
|---|---|
| Jobbet kan ikke læses | Afvises → `notification-service.email-jobs.dlq` |
| Mailserveren svarer ikke | 3 forsøg, derefter resultat `FAILED` (jobbet tabes ikke) |
| Function dør midt i et job | Jobbet er ikke kvitteret → kommer tilbage i køen → næste function sender det (at-least-once) |
| Function hænger | `activeDeadlineSeconds: 300` stopper den; ukvitterede jobs går tilbage i køen |

Jobbet kvitteres først, når RabbitMQ har bekræftet resultatet (publisher confirms).

## Konfiguration (miljøvariabler)
| Variabel | Standard |
|---|---|
| `RABBITMQ_HOST` / `RABBITMQ_PORT` / `RABBITMQ_USER` / `RABBITMQ_PASSWORD` | `localhost` / `5672` / `guest` / `guest` |
| `JOBS_QUEUE` / `RESULTS_QUEUE` | `notification-service.email-jobs` / `notification-service.email-results` |
| `MAIL_HOST` / `MAIL_PORT` / `MAIL_USER` / `MAIL_PASSWORD` / `MAIL_FROM` | `localhost` / `1025` / – / – / `no-reply@bioflix.local` |
| `MAX_JOBS` | `100` – højst så mange jobs pr. kørsel |
| `SEND_ATTEMPTS` / `BACKOFF_MS` | `3` / `1000` |

## Kør og test

```bash
mvn verify      # unit + integration (Testcontainers: RabbitMQ, Mailpit)
```

## Kubernetes (lokalt, Docker Desktop)

Manifestet ligger i `kubernetes/scaledjob.yaml`: Secret (RabbitMQ-adressen til KEDA), TriggerAuthentication og
ScaledJob. Kræver KEDA i klyngen og notification-service med `MAIL_DELIVERY=queue` (sat i dens deployment.yaml).

```bash
kubectl apply --server-side -f https://github.com/kedacore/keda/releases/download/v2.21.1/keda-2.21.1.yaml
kubectl apply -R -f kubernetes
```

Imaget hentes fra Docker Hub (`ottodyva/email-function:latest`), hvor CI-pipelinen pusher det på `main`.
Hvert job starter en ny pod, så et nyt image bruges automatisk ved næste job. Se det skalere:

```bash
kubectl get scaledjob email-function    # READY True, ACTIVE False = ingen mails venter, 0 pods
kubectl get jobs,pods -l service=email-function -w
```
