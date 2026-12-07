import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Scanner;

/**
 * Deploys the whole BioFlix system to the local Kubernetes cluster in Docker Desktop with one command.
 * It is the Kubernetes version of StartBioFlix.java (which uses docker compose).
 *
 * The images are NOT built here: every service is pulled from Docker Hub, where its CI pipeline pushed it
 * (umairtafail/..., tmil24/..., ottodyva/...). So this tests the "deployed" version of the system.
 *
 * Needs: Docker Desktop with Kubernetes turned on (Settings -> Kubernetes), kubectl and Java 17+.
 * Run it from the repo root:
 *
 *   java DeployBioFlix.java                  deploy everything (same as "up")
 *   java DeployBioFlix.java up               1. RabbitMQ + Mailpit  2. all services  3. e-mail function (KEDA)
 *                                            4. monitoring, then waits
 *   java DeployBioFlix.java status           show pods, autoscalers and the addresses
 *   java DeployBioFlix.java logs booking-service   follow the logs of one service (Ctrl+C to stop)
 *   java DeployBioFlix.java stop             stop every pod (replicas 0) - data and settings are kept
 *   java DeployBioFlix.java reset            delete EVERYTHING incl. all databases (asks first)
 *
 * After "stop", "up" starts everything again with the same data.
 *
 * In IntelliJ: right-click the file -> Run 'DeployBioFlix.main()', and put "status", "stop" etc. in
 * Program arguments. Set the working directory to the repo root.
 */
public class DeployBioFlix {

    /** The only cluster this script works on - it must never touch a real/shared cluster by accident. */
    private static final String CONTEXT = "docker-desktop";

    /** Shared things the services need first (RabbitMQ, Mailpit). */
    private static final String INFRASTRUCTURE = "infrastructure/kubernetes";

    /** Prometheus, Loki, Alloy and Grafana (namespace "monitoring"). */
    private static final String MONITORING = "monitoring/kubernetes";

    /** The serverless e-mail function (KEDA ScaledJob) - it sends the e-mails that notification-service queues. */
    private static final String EMAIL_FUNCTION = "Email-Function/kubernetes";

    /** KEDA starts the e-mail function when e-mails are waiting. Same version as in Email-Function/README.md. */
    private static final String KEDA =
            "https://github.com/kedacore/keda/releases/download/v2.21.1/keda-2.21.1.yaml";

    /** Each service folder (its kubernetes/ folder also contains its own database). Gateway last. */
    private static final List<String> SERVICES = List.of(
            "User-Service-main", "Catalog-Service-main", "Booking-Service-main", "Payment-Service-main",
            "Ticket-Service-main", "Notification-Service-main", "Gateway-Service-main");

    /** The Deployment names to wait for (same order). */
    private static final List<String> DEPLOYMENTS = List.of(
            "user-service", "catalog-service", "booking-service", "payment-service",
            "ticket-service", "notification-service", "gateway-service");

    private static final int GATEWAY_PORT = 30080;
    private static final Duration ROLLOUT_TIMEOUT = Duration.ofMinutes(5);

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2))
            .proxy(HttpClient.Builder.NO_PROXY)
            .build();

    public static void main(String[] args) throws Exception {
        File root = findRepoRoot();
        String command = args.length == 0 ? "up" : args[0].toLowerCase();

        requireKubectl(root);
        requireLocalCluster(root);

        switch (command) {
            case "up", "deploy", "start" -> up(root);
            case "status", "ps" -> status(root);
            case "logs" -> {
                if (args.length < 2) {
                    System.out.println("Use: java DeployBioFlix.java logs <service>, e.g. logs booking-service");
                    System.exit(1);
                }
                exit(kubectl(root, "logs", "-f", "deployment/" + args[1], "--tail", "200"));
            }
            case "stop", "down" -> stop(root);
            case "reset" -> reset(root);
            default -> {
                System.out.println("Unknown command: " + command);
                System.out.println("Use: up | status | logs <service> | stop | reset");
                System.exit(1);
            }
        }
    }

    // ------------------------------------------------------------------ commands

    private static void up(File root) throws Exception {
        step("1/4  Shared infrastructure: RabbitMQ and Mailpit (" + INFRASTRUCTURE + ")");
        mustSucceed(kubectl(root, "apply", "-f", INFRASTRUCTURE), "applying " + INFRASTRUCTURE);
        // After "stop" everything has 0 replicas, and apply does not change that by itself
        // (an autoscaler never scales up from 0 either). Only what is at 0 is started again.
        startStopped(root, "default");

        System.out.println("  Waiting for RabbitMQ - the services need it when they start ...");
        mustSucceed(kubectl(root, "rollout", "status", "statefulset/rabbitmq", "--timeout=180s"),
                "waiting for RabbitMQ (check: kubectl describe pod rabbitmq-0)");

        step("2/4  Services - images are pulled from Docker Hub");
        for (String service : SERVICES) {
            File folder = new File(root, service + "/kubernetes");
            if (!folder.isDirectory()) {
                System.out.println("  (skipped " + service + " - no kubernetes folder)");
                continue;
            }
            System.out.println("  " + service);
            mustSucceed(kubectl(root, "apply", "-R", "-f", service + "/kubernetes"), "applying " + service);
        }

        step("3/4  Serverless e-mail function: KEDA + Email-Function (" + EMAIL_FUNCTION + ")");
        System.out.println("  Installing KEDA (namespace keda) - it starts the e-mail function when e-mails are waiting");
        mustSucceed(kubectl(root, "apply", "--server-side", "-f", KEDA), "installing KEDA (needs internet)");
        mustSucceed(kubectl(root, "wait", "--for=condition=Available", "deployment", "--all", "-n", "keda",
                "--timeout=180s"), "waiting for KEDA (check: kubectl get pods -n keda)");
        mustSucceed(kubectl(root, "apply", "-R", "-f", EMAIL_FUNCTION), "applying " + EMAIL_FUNCTION);

        step("4/4  Monitoring: Prometheus, Loki, Alloy, Grafana (" + MONITORING + ")");
        mustSucceed(kubectl(root, "apply", "-f", MONITORING), "applying " + MONITORING);
        startStopped(root, "monitoring");

        step("Waiting for the services (first time: images are downloaded, that can take a few minutes)");
        List<String> notReady = new ArrayList<>();
        for (String deployment : DEPLOYMENTS) {
            System.out.println("  " + deployment);
            int code = kubectl(root, "rollout", "status", "deployment/" + deployment,
                    "--timeout=" + ROLLOUT_TIMEOUT.toSeconds() + "s");
            if (code != 0) {
                notReady.add(deployment);
            }
        }

        step("Waiting for the gateway on http://localhost:" + GATEWAY_PORT);
        boolean gatewayOk = waitFor("http://localhost:" + GATEWAY_PORT + "/actuator/health", Duration.ofMinutes(2));

        step("Pods");
        kubectl(root, "get", "pods");

        System.out.println();
        if (notReady.isEmpty() && gatewayOk) {
            System.out.println("BioFlix is running in Kubernetes:");
        } else {
            System.out.println("BioFlix is deployed, but not everything is ready yet:");
            for (String deployment : notReady) {
                System.out.println("  - " + deployment + " is not ready. Look at:");
                System.out.println("      kubectl get pods -l service=" + deployment);
                System.out.println("      kubectl logs deployment/" + deployment + " --tail 50");
                System.out.println("      kubectl describe pod -l service=" + deployment
                        + "   (ImagePullBackOff = image missing on Docker Hub, CrashLoopBackOff = see logs)");
            }
            if (!gatewayOk) {
                System.out.println("  - the gateway does not answer on port " + GATEWAY_PORT + " yet.");
            }
            System.out.println();
        }
        printAddresses();
    }

    /** Sets replicas from 0 to 1 (after "stop") - anything already running is left alone. */
    private static void startStopped(File root, String namespace) throws Exception {
        quietKubectl(root, "scale", "statefulset", "--all", "--current-replicas=0", "--replicas=1", "-n", namespace);
        quietKubectl(root, "scale", "deployment", "--all", "--current-replicas=0", "--replicas=1", "-n", namespace);
    }

    /** Like kubectl(...), but without output - for steps where "nothing to do" messages are expected. */
    private static int quietKubectl(File root, String... args) throws IOException, InterruptedException {
        List<String> cmd = new ArrayList<>(List.of("kubectl", "--context", CONTEXT));
        cmd.addAll(Arrays.asList(args));
        Process process = new ProcessBuilder(cmd).directory(root)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start();
        return process.waitFor();
    }

    private static void status(File root) throws Exception {
        step("Pods (default namespace)");
        kubectl(root, "get", "pods");
        step("Autoscalers");
        kubectl(root, "get", "hpa");
        step("E-mail function (READY True = KEDA watches the queue, no pods while no e-mails wait)");
        kubectl(root, "get", "scaledjob", "email-function");
        kubectl(root, "get", "jobs,pods", "-l", "service=email-function");
        step("Monitoring (namespace monitoring)");
        kubectl(root, "get", "pods", "-n", "monitoring");
        System.out.println();
        printAddresses();
    }

    /** Scales every Deployment and StatefulSet to 0. Nothing is deleted, so all data is kept. */
    private static void stop(File root) throws Exception {
        step("Stopping all pods (replicas 0) - databases, settings and RabbitMQ data are kept");
        kubectl(root, "scale", "deployment", "--all", "--replicas=0");
        kubectl(root, "scale", "statefulset", "--all", "--replicas=0");
        kubectl(root, "scale", "deployment", "--all", "--replicas=0", "-n", "monitoring");
        System.out.println();
        System.out.println("Stopped. Start again with: java DeployBioFlix.java up");
    }

    /** Deletes everything, including the PersistentVolumeClaims - all bookings, users etc. are gone. */
    private static void reset(File root) throws Exception {
        System.out.print("This DELETES BioFlix from Kubernetes, including ALL databases. Type 'yes' to continue: ");
        String answer = new Scanner(System.in, StandardCharsets.UTF_8).nextLine().trim();
        if (!answer.equalsIgnoreCase("yes")) {
            System.out.println("Cancelled.");
            return;
        }
        step("Deleting monitoring");
        kubectl(root, "delete", "-f", MONITORING, "--ignore-not-found");
        step("Deleting the e-mail function and KEDA");
        kubectl(root, "delete", "-R", "-f", EMAIL_FUNCTION, "--ignore-not-found");
        kubectl(root, "delete", "-f", KEDA, "--ignore-not-found");
        step("Deleting services and their databases");
        List<String> reversed = new ArrayList<>(SERVICES);
        java.util.Collections.reverse(reversed);
        for (String service : reversed) {
            if (new File(root, service + "/kubernetes").isDirectory()) {
                kubectl(root, "delete", "-R", "-f", service + "/kubernetes", "--ignore-not-found");
            }
        }
        step("Deleting RabbitMQ and Mailpit");
        kubectl(root, "delete", "-f", INFRASTRUCTURE, "--ignore-not-found");
        kubectl(root, "delete", "pvc", "data-rabbitmq-0", "--ignore-not-found");
        System.out.println();
        System.out.println("Everything is deleted. Deploy again with: java DeployBioFlix.java up");
    }

    // ------------------------------------------------------------------ helpers

    private static void printAddresses() {
        System.out.println("  API (gateway)     http://localhost:" + GATEWAY_PORT);
        System.out.println("  Frontend          cd bioflix-frontend, then:");
        System.out.println("                      PowerShell:  $env:GATEWAY_URL=\"http://localhost:" + GATEWAY_PORT
                + "\"; npm run dev");
        System.out.println("                      Mac/Linux:   GATEWAY_URL=http://localhost:" + GATEWAY_PORT
                + " npm run dev");
        System.out.println("                    -> http://localhost:5173");
        System.out.println("  RabbitMQ UI       http://localhost:31672   (guest / guest)");
        System.out.println("  Mailpit           http://localhost:30825   (all e-mails)");
        System.out.println("  Grafana           http://localhost:30300   (dashboard: BioFlix -> BioFlix - RabbitMQ)");
        System.out.println("  Prometheus        http://localhost:30091");
        System.out.println();
        System.out.println("Delete everything again with: java DeployBioFlix.java reset   (frees the RAM)");
    }

    /** Runs "kubectl <args>" in the repo root, always against the docker-desktop cluster, with live output. */
    private static int kubectl(File root, String... args) throws IOException, InterruptedException {
        List<String> cmd = new ArrayList<>(List.of("kubectl", "--context", CONTEXT));
        cmd.addAll(Arrays.asList(args));
        Process process = new ProcessBuilder(cmd).directory(root).inheritIO().start();
        return process.waitFor();
    }

    private static void mustSucceed(int code, String what) {
        if (code != 0) {
            System.err.println("\nFailed while " + what + " (exit code " + code + "). See the output above.");
            System.exit(code);
        }
    }

    private static void requireKubectl(File root) throws InterruptedException {
        try {
            Process p = new ProcessBuilder("kubectl", "version", "--client").directory(root)
                    .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            if (p.waitFor() != 0) {
                throw new IOException("kubectl failed");
            }
        } catch (IOException e) {
            System.err.println("Could not run 'kubectl'. It comes with Docker Desktop - turn on Kubernetes in");
            System.err.println("Docker Desktop (Settings -> Kubernetes -> Enable Kubernetes) and open a new terminal.");
            System.exit(1);
        }
    }

    /** Stops unless the docker-desktop cluster exists and answers. */
    private static void requireLocalCluster(File root) throws IOException, InterruptedException {
        Process p = new ProcessBuilder("kubectl", "--context", CONTEXT, "get", "nodes")
                .directory(root).redirectErrorStream(true).start();
        String output = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (p.waitFor() != 0) {
            System.err.println("The Kubernetes cluster '" + CONTEXT + "' is not running.");
            System.err.println("Turn it on in Docker Desktop (Settings -> Kubernetes -> Enable Kubernetes -> Apply)");
            System.err.println("and wait until it says 'Kubernetes running'.");
            System.err.println();
            System.err.println(output.trim());
            System.exit(1);
        }
    }

    /** The repo root: the working directory or one of its parents. */
    private static File findRepoRoot() {
        File dir = new File("").getAbsoluteFile();
        while (dir != null) {
            if (new File(dir, INFRASTRUCTURE).isDirectory() && new File(dir, "Gateway-Service-main").isDirectory()) {
                return dir;
            }
            dir = dir.getParentFile();
        }
        System.err.println("Could not find the BioFlix root (infrastructure/kubernetes + Gateway-Service-main).");
        System.err.println("Run this from the repo root, or set the working directory to it in IntelliJ.");
        System.exit(1);
        return null;
    }

    /** Polls a URL until it answers 2xx or the timeout runs out. */
    private static boolean waitFor(String url, Duration timeout) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        HttpRequest request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(3)).GET().build();
        int dots = 0;
        while (System.nanoTime() < deadline) {
            try {
                HttpResponse<Void> response = HTTP.send(request, HttpResponse.BodyHandlers.discarding());
                if (response.statusCode() / 100 == 2) {
                    if (dots > 0) System.out.println();
                    System.out.println("  OK " + url);
                    return true;
                }
            } catch (IOException ignored) {
                // not up yet
            }
            System.out.print(".");
            if (++dots % 60 == 0) System.out.println();
            Thread.sleep(2000);
        }
        if (dots > 0) System.out.println();
        return false;
    }

    private static void step(String text) {
        System.out.println("\n==> " + text);
    }

    private static void exit(int code) {
        System.exit(code);
    }
}
