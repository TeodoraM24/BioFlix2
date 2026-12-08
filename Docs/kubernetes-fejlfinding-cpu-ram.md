# BioFlix i Kubernetes – når computeren ikke kan følge med (CPU/RAM)

Guide til når `java DeployBioFlix.java` ikke bliver færdig, eller pods bliver ved med at genstarte.
Gælder Docker Desktop Kubernetes på Windows (WSL 2).

**Bare vil have det til at køre?** Følg [afsnit 6 – Trin for trin](#6-trin-for-trin--fra-start-til-slut).

---

## 1. Hvad er problemet?

Hele BioFlix i Kubernetes er **mange ting der starter på én gang**:

| Hvad | Antal |
|---|---|
| Java-services (user, catalog, booking, payment, ticket, notification, gateway) | 7 × **2 pods** = 14 |
| Databaser (Postgres/Mongo) | 6 |
| RabbitMQ, Mailpit | 2 |
| KEDA (til e-mail-funktionen) | 3 |
| Monitoring (Prometheus, Loki, Alloy, Grafana) | 4 |
| Kubernetes selv | ~1 GB RAM |

En Spring Boot-service bruger typisk **300–500 MB RAM** og **meget CPU mens den starter** (20–60 sekunder).
Starter 14 af dem samtidig, kan en almindelig bærbar ikke følge med.

### Den onde cirkel

1. Alle services starter samtidig → CPU'en er på 100 %.
2. Hver service bliver derfor langsom til at starte (fx 60 sek. i stedet for 15).
3. Kubernetes tjekker efter **45 sekunder** om servicen svarer (*liveness probe*). Gør den ikke det,
   bliver den **dræbt og startet forfra** (`Exit Code 143`).
4. Den nye start bruger igen CPU → de andre bliver også for langsomme → de bliver også dræbt …
5. Til sidst crasher selv RabbitMQ og databaserne, fordi maskinen er helt overbelastet.

### Ekstra problem: HPA skalerer op under opstart

Hver service har en **HPA** (autoscaler) med `minReplicas: 2` og `maxReplicas: 5`. Den bestemmer over
`replicas: 2` i `deployment.yaml`.

- Hver pod har `cpu: 100m` som *request* (1/10 kerne).
- Under opstart bruger Java let en hel kerne → for HPA ligner det **1000 % belastning**.
- HPA skalerer derfor op til **5 pods** – selvom der ingen trafik er – og gør det hele værre.

HPA kan kun gøre det, hvis **metrics-server** er installeret i klyngen. Uden den står der
`cpu: <unknown>/70%` i `kubectl get hpa`, og så skalerer den ikke.

### GPU'en hjælper ikke

Java, databaser og RabbitMQ kan kun bruge **CPU og RAM**. GPU'en bruges slet ikke.

---

## 2. Sådan ser det ud (symptomer)

I scriptets output:
```
Waiting for deployment "booking-service" rollout to finish: 0 of 2 updated replicas are available...
error: timed out waiting for the condition
error: deployment "booking-service" exceeded its progress deadline
```
"Condition" = *alle pods i deploymentet er klar*. Scriptet venter 5 minutter pr. service. Det er **ikke en fejl i
koden** – det betyder bare "blev ikke klar i tide".

I `kubectl get pods`:

| Status | Betyder |
|---|---|
| `0/1 Running` med mange RESTARTS | Starter, men bliver dræbt før den er klar (for langsom) |
| `CrashLoopBackOff` | Er crashet flere gange; Kubernetes venter længere og længere mellem forsøg |
| `Pending` | Der er ikke RAM/CPU nok i klyngen til at starte poden overhovedet |
| `ImagePullBackOff` | Imaget kan ikke hentes fra Docker Hub (andet problem, ikke CPU/RAM) |
| `1/1 Running` | Alt er godt |

Crasher **også `rabbitmq-0` eller en database**, er det næsten sikkert overbelastning – ikke vores kode.

---

## 3. Find ud af hvad der sker

```powershell
kubectl get pods                                  # status og restarts for alle pods
kubectl get hpa                                   # MAXPODS, REPLICAS, og om CPU kan måles
kubectl describe pod -l service=booking-service   # se "Events" nederst
kubectl logs deployment/booking-service --tail 50              # loggen nu
kubectl logs deployment/booking-service --previous --tail 50   # loggen fra sidste gang den crashede
kubectl describe pod rabbitmq-0                   # står der OOMKilled = for lidt RAM
kubectl describe node docker-desktop              # "Allocated resources" = hvor meget er brugt
```

Hvad man leder efter i **Events**:

| Besked | Årsag |
|---|---|
| `Liveness probe failed ... connection refused` + `will be restarted` | For langsom opstart (CPU) |
| `Insufficient memory` / `Insufficient cpu` | Ikke plads til flere pods (RAM/CPU) |
| `OOMKilled` | Containeren brugte mere RAM end den måtte |
| `Failed to pull image` | Image-problem, ikke CPU/RAM |

Tjek også computeren: **Jobliste → Ydeevne**. Står CPU eller hukommelse på 90–100 %, er det overbelastning.

---

## 4. Løsning nu – "let tilstand" (uden at slette noget)

Kør i repo-mappen, **mens systemet kører**. Ingen `reset` nødvendig.

```powershell
# 1. Fjern autoscalerne (kun i din klynge – yaml-filerne ændres ikke)
kubectl delete hpa --all

# 2. 1 pod pr. service i stedet for 2 (halverer antallet af Java-pods)
kubectl scale deployment --all --replicas=1

# 3. Stop monitoring midlertidigt
kubectl scale deployment --all --replicas=0 -n monitoring
```

Vent **3–5 minutter**, og tjek:
```powershell
kubectl get pods
```
Alle skal være `1/1 Running`, og RESTARTS skal stoppe med at stige.

Vil du have Grafana igen, når alt kører stabilt:
```powershell
kubectl scale deployment --all --replicas=1 -n monitoring
```
Begynder services at crashe igen, så sæt monitoring tilbage til 0.

> Næste gang du kører `java DeployBioFlix.java`, bliver HPA'erne og 2 pods oprettet igen fra yaml-filerne.
> Så skal kommandoerne ovenfor køres igen (efter scriptet er færdigt).

### Pas på med `kubectl patch` i PowerShell

Windows PowerShell 5.1 fjerner anførselstegn (`"`) på vej til `kubectl`. Derfor fejler fx
```powershell
kubectl patch hpa booking-service --type merge -p '{"spec":{"maxReplicas":2}}'
```
med `invalid character 's' looking for beginning of object key string`.
Brug i stedet kommandoerne ovenfor (`delete hpa` + `scale`), som ikke har anførselstegn.

---

## 5. Første gang: hent images på forhånd

Første gang skal alle images hentes fra Docker Hub (~400 MB hver, ca. 3 GB i alt). Det kan tage længere end
scriptets 5 minutter pr. service. Hent dem før du deployer – Kubernetes i Docker Desktop bruger de samme images:

```powershell
docker pull umairtafail/booking-service
docker pull umairtafail/payment-service
docker pull tmil24/catalog-service
docker pull tmil24/ticket-service
docker pull ottodyva/user-service
docker pull ottodyva/gateway-service
docker pull ottodyva/notification-service
docker pull ottodyva/email-function
```

---

## 6. Trin for trin – fra start til slut

Alle kommandoer køres i **PowerShell** i repo-mappen (`BioFlix2`), medmindre andet står.

### Trin 1 – Gør computeren klar
- Luk alt du ikke bruger: IntelliJ, Discord, spil, mange browserfaner.
- Stop docker compose, hvis det kører – **kør aldrig compose og Kubernetes samtidig**:
  ```powershell
  docker compose down
  ```

### Trin 2 – Start Kubernetes
- Åbn Docker Desktop → **Settings → Kubernetes** → **Enable Kubernetes** → **Apply**.
- Vent til der står grønt "Kubernetes running" nederst. Tjek:
  ```powershell
  kubectl --context docker-desktop get nodes
  ```
  Der skal stå `docker-desktop   Ready`.

### Trin 3 – Hent images (kun første gang, eller når der er nye versioner)
```powershell
docker pull umairtafail/booking-service
docker pull umairtafail/payment-service
docker pull tmil24/catalog-service
docker pull tmil24/ticket-service
docker pull ottodyva/user-service
docker pull ottodyva/gateway-service
docker pull ottodyva/notification-service
docker pull ottodyva/email-function
```

### Trin 4 – Deploy hele systemet
```powershell
java DeployBioFlix.java
```
Lad det køre færdigt, også hvis der står `timed out waiting for the condition` eller "not ready" – det er ikke
en fejl, se afsnit 2.

### Trin 5 – Let tilstand (på en svagere computer)
Kør lige efter scriptet er færdigt:
```powershell
kubectl delete hpa --all
kubectl scale deployment --all --replicas=1
kubectl scale deployment --all --replicas=0 -n monitoring
```
Springes over på en kraftig computer, hvor alt allerede er `1/1 Running`.

### Trin 6 – Vent og tjek
Vent 3–5 minutter, og kør:
```powershell
kubectl get pods
```
Alle skal være `1/1 Running`, og RESTARTS må ikke stige mere. Tjek gatewayen i browseren:
http://localhost:30080/actuator/health → `{"status":"UP"}`.

Vil du have Grafana med (kun når alt kører stabilt):
```powershell
kubectl scale deployment --all --replicas=1 -n monitoring
```

### Trin 7 – Start frontenden
I et **nyt** PowerShell-vindue:
```powershell
cd bioflix-frontend
$env:GATEWAY_URL="http://localhost:30080"; npm run dev
```
Variablen og `npm run dev` skal stå på **samme linje i samme vindue**. Bruger du **cmd** i stedet for PowerShell:
```cmd
cd bioflix-frontend
set GATEWAY_URL=http://localhost:30080 && npm run dev
```
Åbn http://localhost:5173.

> Får du `[vite] http proxy error ... ECONNREFUSED` i terminalen, er `GATEWAY_URL` ikke sat – så prøver
> frontenden compose-gatewayen (port 8090), som ikke kører. Stop med **Ctrl+C** og start igen som ovenfor.

### Trin 8 – Test flowet
1. Log ind (Quick login "Anna"), vælg en film, vælg sæder og book.
2. Betal (Stripe kører i dev mode – intet rigtigt kort).
3. Tjek at bookingen er **Confirmed**, betalingen **Completed**, og billetterne findes under **Tickets**.
4. Tjek mails i **Mailpit**: http://localhost:30825 (velkomst, kvittering, bekræftelse, billetter).
5. (Valgfrit) **Grafana**: http://localhost:30300 → BioFlix → BioFlix – RabbitMQ.

Alle adresser står i afsnit 7.

### Trin 9 – Ryd op
Se afsnit 8.

---

## 7. Alle adresser (localhost)

### Kubernetes (`java DeployBioFlix.java`)

| Hvad | Adresse | Bemærkning |
|---|---|---|
| **Frontend** | http://localhost:5173 | Startes selv med `npm run dev` (trin 7) |
| **API Gateway** | http://localhost:30080 | Den eneste service der kan nås udefra – alle API-kald går herigennem |
| Gateway health | http://localhost:30080/actuator/health | Skal svare `{"status":"UP"}` |
| Film (eksempel på API-kald) | http://localhost:30080/api/v1/movies | Samme sti som frontenden bruger |
| **RabbitMQ UI** | http://localhost:31672 | Login `guest` / `guest` – køer, beskeder, consumers |
| **Mailpit** | http://localhost:30825 | Alle mails systemet sender |
| **Grafana** | http://localhost:30300 | Dashboard: BioFlix → BioFlix – RabbitMQ (kræver at monitoring kører) |
| **Prometheus** | http://localhost:30091 | Targets: http://localhost:30091/targets |

User, catalog, booking, payment, ticket og notification har **ingen** egen adresse udefra i Kubernetes –
de nås kun inde i klyngen via gatewayen.

### Docker compose (`java StartBioFlix.java` / `docker compose up`) – til sammenligning

| Hvad | Adresse |
|---|---|
| Frontend | http://localhost:5173 (`npm run dev` uden `GATEWAY_URL`) |
| API Gateway | http://localhost:8090 |
| RabbitMQ UI | http://localhost:15672 (guest / guest) |
| Mailpit | http://localhost:8025 |
| Grafana | http://localhost:3001 |
| Prometheus | http://localhost:9091 |

Kør ikke compose og Kubernetes på samme tid.

---

## 8. Ryd op bagefter (få RAM'en tilbage)

```powershell
java DeployBioFlix.java reset     # sletter alt BioFlix i klyngen (skriv yes)
```
Luk derefter Docker Desktop med **Quit** og kør:
```powershell
wsl --shutdown
```
Tjek i Joblisten at **vmmemWSL** er væk. Det er ikke nok bare at lukke Docker-vinduet.

---

## 9. Kommando-oversigt

| Situation | Kommando |
|---|---|
| Se status | `kubectl get pods` / `java DeployBioFlix.java status` |
| Se autoscalere | `kubectl get hpa` |
| Hvorfor fejler en pod | `kubectl describe pod -l service=<navn>` (Events nederst) |
| Log fra sidste crash | `kubectl logs deployment/<navn> --previous --tail 50` |
| Let tilstand | `kubectl delete hpa --all` → `kubectl scale deployment --all --replicas=1` |
| Stop monitoring | `kubectl scale deployment --all --replicas=0 -n monitoring` |
| Start monitoring | `kubectl scale deployment --all --replicas=1 -n monitoring` |
| Genstart én service | `kubectl rollout restart deployment/<navn>` |
| Start frontend mod k8s (PowerShell) | `$env:GATEWAY_URL="http://localhost:30080"; npm run dev` |
| Tjek gateway | http://localhost:30080/actuator/health |
| Slet alt | `java DeployBioFlix.java reset` |
| Frigør RAM helt | Quit Docker Desktop → `wsl --shutdown` |

---

## 10. Den varige løsning (ikke lavet endnu)

- **startupProbe** i hver services `deployment.yaml`: Kubernetes venter fx op til 3 minutter på at en service
  starter, før liveness-tjekket begynder. Så bliver langsomme services ikke dræbt under opstart.
- **`behavior.scaleUp.stabilizationWindowSeconds`** i hver `hpa.yaml`: HPA venter et par minutter før den
  skalerer op, så opstarts-CPU ikke giver 5 pods.

Begge dele skal laves af den, der ejer servicen (eller efter aftale i gruppen).
