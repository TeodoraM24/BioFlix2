import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Scanner;

/**
 * Starts the whole BioFlix backend from the repo root with one command.
 *
 * It uses the root docker-compose.yml, which already contains every service, its own database,
 * RabbitMQ and Mailpit. Only Docker (with Docker Compose) and Java 17+ are needed. No Maven is needed
 * on your machine, because each service is built inside its Dockerfile.
 *
 * Put this file in the repo root (next to docker-compose.yml) and run it from there:
 *
 *   java StartBioFlix.java                     start everything (builds what is new or changed)
 *   java StartBioFlix.java start user-service  start only some services (+ what they depend on)
 *   java StartBioFlix.java status              show which containers run
 *   java StartBioFlix.java logs booking-service  follow the logs of one service (Ctrl+C to stop)
 *   java StartBioFlix.java stop                stop everything (data is kept)
 *   java StartBioFlix.java reset               stop everything and DELETE all databases (asks first)
 *
 * Ports: set GATEWAY_PORT=8090 (etc.) in the root .env file if 8080 is taken – both docker compose and
 * this class read it.
 *
 * In IntelliJ: right-click the file → Run 'StartBioFlix.main()', and put "stop", "status" etc. in
 * Program arguments. Set the working directory to the repo root.
 */
public class StartBioFlix {

    // Read from environment variables or the root .env file (the same file docker compose reads)
    private static int GATEWAY_PORT = 8090;
    private static int RABBITMQ_UI_PORT = 15672;
    private static int MAILPIT_UI_PORT = 8025;
    private static final Map<String, String> DOT_ENV = new HashMap<>();
    private static final Duration STARTUP_TIMEOUT = Duration.ofMinutes(5);

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2))
            .proxy(HttpClient.Builder.NO_PROXY)
            .build();

    public static void main(String[] args) throws Exception {
        File root = findRepoRoot();
        loadDotEnv(root);
        GATEWAY_PORT = envInt("GATEWAY_PORT", 8090);
        RABBITMQ_UI_PORT = envInt("RABBITMQ_UI_PORT", 15672);
        MAILPIT_UI_PORT = envInt("MAILPIT_UI_PORT", 8025);
        String command = args.length == 0 ? "start" : args[0].toLowerCase();
        List<String> rest = Arrays.asList(args).subList(Math.min(1, args.length), args.length);

        requireDocker(root);

        switch (command) {
            case "start", "up" -> start(root, rest);
            case "stop", "down" -> exit(compose(root, "down"));
            case "reset" -> reset(root);
            case "status", "ps" -> exit(compose(root, "ps"));
            case "logs" -> exit(compose(root, concat(List.of("logs", "-f", "--tail", "200"), rest)));
            default -> {
                System.out.println("Unknown command: " + command);
                System.out.println("Use: start [service...] | stop | reset | status | logs <service>");
                System.exit(1);
            }
        }
    }

    // ------------------------------------------------------------------ commands

    private static void start(File root, List<String> services) throws Exception {
        step("Building and starting " + (services.isEmpty() ? "all services" : String.join(", ", services)));
        System.out.println("  First time this builds every service with Maven inside Docker – that can take several minutes.");
        System.out.println("  Services that are already built and unchanged are reused from the Docker cache.\n");

        int code = compose(root, concat(List.of("up", "--build", "-d", "--remove-orphans"), services));
        if (code != 0) {
            System.err.println("\ndocker compose failed (exit code " + code + "). See the output above.");
            System.exit(code);
        }

        boolean gatewayStarting = services.isEmpty() || services.contains("gateway-service");
        if (gatewayStarting) {
            step("Waiting for the gateway on port " + GATEWAY_PORT);
            if (!waitFor("http://localhost:" + GATEWAY_PORT + "/actuator/health", STARTUP_TIMEOUT)) {
                System.err.println("\nThe gateway did not become healthy within " + STARTUP_TIMEOUT.toMinutes()
                        + " min. Check: java StartBioFlix.java logs gateway-service");
                compose(root, "ps");
                System.exit(1);
            }

            // Spring services start slower than the gateway – a public catalog call proves the path works
            step("Waiting for catalog-service behind the gateway");
            boolean catalogOk = waitFor("http://localhost:" + GATEWAY_PORT + "/api/v1/movies", Duration.ofMinutes(2));
            if (!catalogOk) {
                System.out.println("  catalog-service is not answering yet – it may still be starting.");
            }
        }

        step("Containers");
        compose(root, "ps");

        System.out.println();
        System.out.println("BioFlix is running:");
        System.out.println("  API (gateway)   http://localhost:" + GATEWAY_PORT);
        System.out.println("  RabbitMQ UI     http://localhost:" + RABBITMQ_UI_PORT + "   (guest / guest)");
        System.out.println("  Mailpit         http://localhost:" + MAILPIT_UI_PORT + "   (all e-mails)");
        System.out.println("  Frontend        cd bioflix-frontend && npm run dev   → http://localhost:5173");
        System.out.println();
        System.out.println("Stop with: java StartBioFlix.java stop");
    }

    private static void reset(File root) throws Exception {
        System.out.print("This stops everything and DELETES all BioFlix databases. Type 'yes' to continue: ");
        String answer = new Scanner(System.in).nextLine().trim();
        if (!answer.equalsIgnoreCase("yes")) {
            System.out.println("Cancelled.");
            return;
        }
        exit(compose(root, "down", "-v"));
    }

    // ------------------------------------------------------------------ helpers

    /** Runs "docker compose <args>" in the repo root and shows its output live. */
    private static int compose(File root, String... args) throws IOException, InterruptedException {
        return compose(root, Arrays.asList(args));
    }

    private static int compose(File root, List<String> args) throws IOException, InterruptedException {
        List<String> cmd = new ArrayList<>(List.of("docker", "compose"));
        cmd.addAll(args);
        Process process = new ProcessBuilder(cmd).directory(root).inheritIO().start();
        return process.waitFor();
    }

    private static void requireDocker(File root) throws InterruptedException {
        try {
            Process p = new ProcessBuilder("docker", "info").directory(root)
                    .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            if (p.waitFor() != 0) {
                System.err.println("Docker is installed but not running. Start Docker Desktop and try again.");
                System.exit(1);
            }
        } catch (IOException e) {
            System.err.println("Could not find 'docker'. Install Docker Desktop: https://www.docker.com/products/docker-desktop/");
            System.exit(1);
        }
    }

    /** The folder with docker-compose.yml: the working directory or one of its parents. */
    private static File findRepoRoot() {
        File dir = new File("").getAbsoluteFile();
        while (dir != null) {
            if (new File(dir, "docker-compose.yml").isFile() && new File(dir, "Gateway-Service-main").isDirectory()) {
                return dir;
            }
            dir = dir.getParentFile();
        }
        System.err.println("Could not find the BioFlix root (docker-compose.yml + Gateway-Service-main).");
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

    private static List<String> concat(List<String> a, List<String> b) {
        List<String> all = new ArrayList<>(a);
        all.addAll(b);
        return all;
    }

    /** Reads KEY=value lines from <root>/.env (ignores comments and blank lines). */
    private static void loadDotEnv(File root) {
        File file = new File(root, ".env");
        if (!file.isFile()) return;
        try {
            for (String line : Files.readAllLines(file.toPath())) {
                String trimmed = line.trim();
                int eq = trimmed.indexOf('=');
                if (trimmed.isEmpty() || trimmed.startsWith("#") || eq < 1) continue;
                String value = trimmed.substring(eq + 1).trim();
                if (value.length() >= 2 && (value.startsWith("\"") && value.endsWith("\"")
                        || value.startsWith("'") && value.endsWith("'"))) {
                    value = value.substring(1, value.length() - 1);
                }
                DOT_ENV.put(trimmed.substring(0, eq).trim(), value);
            }
        } catch (IOException e) {
            System.out.println("Could not read .env: " + e.getMessage());
        }
    }

    private static int envInt(String name, int fallback) {
        try {
            String value = System.getenv(name) != null ? System.getenv(name) : DOT_ENV.get(name);
            return value == null || value.isBlank() ? fallback : Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}