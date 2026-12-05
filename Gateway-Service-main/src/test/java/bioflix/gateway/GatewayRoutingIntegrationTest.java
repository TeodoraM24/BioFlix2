package bioflix.gateway;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Starts the real gateway with its real route table in front of two small HTTP stubs:
 * a fake user-service (/api/v1/auth/validate) and an echo backend that reports what it received.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "management.prometheus.metrics.export.enabled=true")
class GatewayRoutingIntegrationTest {

    private static final String ANNA = "a91e44f0-1111-4c55-9a43-5d1b7f0e9a21";
    private static final String SPOOFED = "00000000-0000-0000-0000-000000000000";
    private static final AtomicInteger BACKEND_CALLS = new AtomicInteger();
    private static final HttpServer USER_SERVICE = start(GatewayRoutingIntegrationTest::fakeUserService);
    private static final HttpServer BACKEND = start(GatewayRoutingIntegrationTest::echo);

    @DynamicPropertySource
    static void routes(DynamicPropertyRegistry registry) {
        String backend = "http://localhost:" + BACKEND.getAddress().getPort();
        registry.add("app.user-service.url", () -> "http://localhost:" + USER_SERVICE.getAddress().getPort());
        registry.add("USER_SERVICE_URL", () -> backend);
        for (String service : new String[]{"CATALOG", "BOOKING", "PAYMENT", "TICKET", "NOTIFICATION"}) {
            registry.add(service + "_SERVICE_URL", () -> backend);
        }
    }

    @AfterAll
    static void stop() {
        USER_SERVICE.stop(0);
        BACKEND.stop(0);
    }

    @Value("${local.server.port}")
    int port;

    private final HttpClient http = HttpClient.newHttpClient();
    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void protectedRouteWithoutTokenIsRejectedBeforeTheBackend() throws Exception {
        int before = BACKEND_CALLS.get();

        HttpResponse<String> response = send("GET", "/api/bookings/me", null, true);

        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(BACKEND_CALLS.get()).isEqualTo(before);
    }

    @Test
    void validTokenForwardsTheRealIdentityNotTheSpoofedOne() throws Exception {
        HttpResponse<String> response = send("GET", "/api/bookings/me", "Bearer good", true);

        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode seen = json.readTree(response.body());
        assertThat(seen.get("userId").asString()).isEqualTo(ANNA);
        assertThat(seen.get("role").asString()).isEqualTo("CUSTOMER");
        assertThat(seen.get("path").asString()).isEqualTo("/api/bookings/me");
    }

    @Test
    void invalidTokenGets401FromUserService() throws Exception {
        HttpResponse<String> response = send("GET", "/api/v1/tickets/me", "Bearer forged", false);

        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.body()).contains("Invalid token");
    }

    @Test
    void deletedUserGets403() throws Exception {
        HttpResponse<String> response = send("GET", "/api/v1/notifications/me", "Bearer deleted", false);

        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(response.body()).contains("deleted");
    }

    @Test
    void userServiceErrorGives503() throws Exception {
        assertThat(send("GET", "/api/payments/mine", "Bearer boom", false).statusCode()).isEqualTo(503);
    }

    @Test
    void customerTokenIsForwardedAsCustomerToCatalogWrites() throws Exception {
        HttpResponse<String> response = send("POST", "/api/v1/movies", "Bearer good", true);

        assertThat(json.readTree(response.body()).get("role").asString()).isEqualTo("CUSTOMER");
    }

    @Test
    void catalogWriteWithoutTokenIsRejected() throws Exception {
        assertThat(send("POST", "/api/v1/movies", null, true).statusCode()).isEqualTo(401);
    }

    @Test
    void catalogReadsArePublicAndSpoofedHeadersAreRemoved() throws Exception {
        HttpResponse<String> response = send("GET", "/api/v1/movies", null, true);

        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode seen = json.readTree(response.body());
        assertThat(seen.get("userId").isNull()).isTrue();
        assertThat(seen.get("role").isNull()).isTrue();
    }

    @Test
    void seatMapIsPublic() throws Exception {
        assertThat(send("GET", "/api/bookings/showtimes/abc/seats", null, false).statusCode()).isEqualTo(200);
    }

    @Test
    void stripeWebhookNeedsNoTokenButHeadersAreStillRemoved() throws Exception {
        HttpResponse<String> response = send("POST", "/api/payments/webhook/stripe", null, true);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(json.readTree(response.body()).get("role").isNull()).isTrue();
    }

    @Test
    void versionedStripeWebhookNeedsNoTokenEither() throws Exception {
        HttpResponse<String> response = send("POST", "/api/v1/payments/webhook/stripe", null, true);

        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode seen = json.readTree(response.body());
        assertThat(seen.get("path").asString()).isEqualTo("/api/v1/payments/webhook/stripe");
        assertThat(seen.get("role").isNull()).isTrue();
    }

    @Test
    void versionedPaymentRoutesNeedATokenAndGetTheRealIdentity() throws Exception {
        int before = BACKEND_CALLS.get();
        assertThat(send("GET", "/api/v1/payments/me", null, true).statusCode()).isEqualTo(401);
        assertThat(BACKEND_CALLS.get()).isEqualTo(before);

        HttpResponse<String> response = send("GET", "/api/v1/payments/me", "Bearer good", true);

        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode seen = json.readTree(response.body());
        assertThat(seen.get("userId").asString()).isEqualTo(ANNA);
        assertThat(seen.get("path").asString()).isEqualTo("/api/v1/payments/me");
    }

    @Test
    void userRoutesKeepTheTokenForUserServiceToCheck() throws Exception {
        HttpResponse<String> response = send("GET", "/api/v1/users/me", "Bearer anything", true);

        JsonNode seen = json.readTree(response.body());
        assertThat(seen.get("authorization").asString()).isEqualTo("Bearer anything");
        assertThat(seen.get("role").isNull()).isTrue();
    }

    @Test
    void unknownPathIs404() throws Exception {
        assertThat(send("GET", "/api/nothing-here", "Bearer good", false).statusCode()).isEqualTo(404);
    }

    @Test
    void prometheusMetricsAreExposed() throws Exception {
        send("GET", "/api/v1/movies", null, false);

        HttpResponse<String> metrics = send("GET", "/actuator/prometheus", null, false);

        assertThat(metrics.statusCode()).isEqualTo(200);
        assertThat(metrics.body()).contains("application=\"gateway-service\"");
    }

    // ---------------------------------------------------------------- helpers

    private HttpResponse<String> send(String method, String path, String authorization, boolean spoof)
            throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .method(method, HttpRequest.BodyPublishers.noBody());
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        if (spoof) {
            request.header("X-User-Id", SPOOFED).header("X-User-Role", "ADMIN");
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static void fakeUserService(HttpExchange exchange) throws IOException {
        String auth = exchange.getRequestHeaders().getFirst("Authorization");
        switch (auth == null ? "" : auth) {
            case "Bearer good" -> reply(exchange, 200, "{\"userId\":\"%s\",\"role\":\"CUSTOMER\"}".formatted(ANNA));
            case "Bearer deleted" -> reply(exchange, 403, "{\"status\":403,\"detail\":\"This account has been deleted\"}");
            case "Bearer boom" -> reply(exchange, 500, "{}");
            default -> reply(exchange, 401, "{\"status\":401,\"detail\":\"Invalid token\"}");
        }
    }

    private static void echo(HttpExchange exchange) throws IOException {
        BACKEND_CALLS.incrementAndGet();
        reply(exchange, 200, """
                {"method":"%s","path":"%s","userId":%s,"role":%s,"authorization":%s}
                """.formatted(exchange.getRequestMethod(), exchange.getRequestURI().getPath(),
                quoted(exchange.getRequestHeaders().getFirst("X-User-Id")),
                quoted(exchange.getRequestHeaders().getFirst("X-User-Role")),
                quoted(exchange.getRequestHeaders().getFirst("Authorization"))));
    }

    private static String quoted(String value) {
        return value == null ? "null" : "\"" + value + "\"";
    }

    private static void reply(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private interface Handler {
        void handle(HttpExchange exchange) throws IOException;
    }

    private static HttpServer start(Handler handler) {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.createContext("/", handler::handle);
            server.start();
            return server;
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
