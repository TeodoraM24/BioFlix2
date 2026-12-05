package bioflix.systemtest;

import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.ImageFromDockerfile;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

/**
 * System-level test of the booking saga (choreography over RabbitMQ): the real booking-service and payment-service
 * images run together with their own PostgreSQL databases and one RabbitMQ. catalog-service (with MongoDB) is there
 * because booking-service gets the showtime, seat types and prices from it over gRPC.
 * <p>
 * The services never call each other directly:
 * <pre>
 *   booking  --booking.created-->   payment   (creates a PENDING payment)
 *   payment  --payment.completed--> booking   (CONFIRMED)        | payment --payment.failed--> booking (CANCELLED)
 *   booking  --booking.cancelled--> payment   (CANCELLED, or REFUNDED if it was paid = compensation)
 * </pre>
 * payment-service runs in dev mode (STRIPE_ENABLED=false): the test plays Stripe with
 * POST /api/v1/payments/dev/{bookingId}/succeed|fail. Because everything is asynchronous, the test polls until
 * the expected state is reached (eventual consistency).
 */
@Testcontainers
class BookingPaymentSagaTest {

    private static final Duration STARTUP = Duration.ofMinutes(5);
    private static final Duration EVENTUALLY = Duration.ofSeconds(30);
    private static final String ADMIN_ID = "00000000-0000-4000-8000-000000000001";

    private static final Network NETWORK = Network.newNetwork();

    @Container
    static RabbitMQContainer rabbit = new RabbitMQContainer("rabbitmq:4-management-alpine")
            .withNetwork(NETWORK)
            .withNetworkAliases("rabbitmq");

    @Container
    static PostgreSQLContainer bookingDb = new PostgreSQLContainer("postgres:17-alpine")
            .withDatabaseName("bookings_db").withUsername("postgres").withPassword("postgres")
            .withNetwork(NETWORK).withNetworkAliases("booking-db");

    @Container
    static PostgreSQLContainer paymentDb = new PostgreSQLContainer("postgres:17-alpine")
            .withDatabaseName("payments_db").withUsername("postgres").withPassword("postgres")
            .withNetwork(NETWORK).withNetworkAliases("payment-db");

    @Container
    static GenericContainer<?> catalogMongo = new GenericContainer<>("mongo:7.0")
            .withNetwork(NETWORK).withNetworkAliases("catalog-mongo")
            .waitingFor(Wait.forLogMessage(".*Waiting for connections.*", 1));

    @Container
    static GenericContainer<?> catalogService = new GenericContainer<>(image("catalog-service", "../Catalog-Service-main"))
            .withNetwork(NETWORK).withNetworkAliases("catalog-service")
            .withEnv("SPRING_MONGODB_URI", "mongodb://catalog-mongo:27017/catalog_db")
            .withExposedPorts(8082)
            .waitingFor(Wait.forHttp("/actuator/health").forPort(8082).withStartupTimeout(STARTUP))
            .dependsOn(catalogMongo);

    @Container
    static GenericContainer<?> bookingService = new GenericContainer<>(image("booking-service", "../Booking-Service-main"))
            .withNetwork(NETWORK)
            .withEnv("DB_HOST", "booking-db")
            .withEnv("DB_PORT", "5432")
            .withEnv("RABBITMQ_HOST", "rabbitmq")
            .withEnv("CATALOG_GRPC_HOST", "catalog-service")
            .withEnv("CATALOG_GRPC_PORT", "9090")
            .withEnv("APP_CATALOG_TIMEOUT", "10s")   // first gRPC call to a cold container can be slow on CI
            .withEnv("APP_OUTBOX_POLL_INTERVAL", "200ms")
            .withExposedPorts(8083)
            .waitingFor(Wait.forHttp("/actuator/health").forPort(8083).withStartupTimeout(STARTUP))
            .dependsOn(rabbit, bookingDb, catalogService);

    @Container
    static GenericContainer<?> paymentService = new GenericContainer<>(image("payment-service", "../Payment-Service-main"))
            .withNetwork(NETWORK)
            .withEnv("DB_HOST", "payment-db")
            .withEnv("DB_PORT", "5432")
            .withEnv("RABBITMQ_HOST", "rabbitmq")
            .withEnv("STRIPE_ENABLED", "false")      // dev mode: no Stripe account, the test simulates the result
            .withEnv("APP_OUTBOX_POLL_INTERVAL", "200ms")
            .withExposedPorts(8084)
            .waitingFor(Wait.forHttp("/actuator/health").forPort(8084).withStartupTimeout(STARTUP))
            .dependsOn(rabbit, paymentDb);

    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final JsonMapper JSON = JsonMapper.builder().build();

    // ---------------------------------------------------------------- tests

    @Test
    void aPaidBookingIsConfirmed() throws Exception {
        String customer = UUID.randomUUID().toString();
        JsonNode booking = book(customer, createShowtimeInCatalog("Saga: Paid"), "A", 1);
        String bookingId = booking.get("id").asString();

        // booking.created -> payment-service creates a pending payment for the booking's amount
        JsonNode payment = eventuallyPayment(customer, bookingId, p -> "PENDING".equals(p.get("status").asString()));
        assertThat(payment.get("amount").asInt()).isEqualTo(booking.get("totalAmount").asInt());
        assertThat(payment.get("currency").asString()).isEqualTo("DKK");

        // "Stripe" says paid -> payment.completed -> booking CONFIRMED
        assertThat(devPayment(bookingId, "succeed").statusCode()).isEqualTo(200);

        JsonNode confirmed = eventuallyBooking(customer, bookingId, b -> "CONFIRMED".equals(b.get("status").asString()));
        assertThat(confirmed.get("paid").asBoolean()).isTrue();
        assertThat(payment(customer, bookingId).get("status").asString()).isEqualTo("COMPLETED");

        // one correlationId (= bookingId) in the logs of both services
        assertThat(bookingService.getLogs()).contains("[booking-service," + bookingId + "]");
        assertThat(paymentService.getLogs()).contains("[payment-service," + bookingId + "]");

        // business metrics
        assertThat(metric(bookingUrl("/actuator/prometheus"), "bioflix_bookings", "CONFIRMED")).isGreaterThanOrEqualTo(1);
        assertThat(metric(paymentUrl("/actuator/prometheus"), "bioflix_payments", "COMPLETED")).isGreaterThanOrEqualTo(1);
    }

    @Test
    void aFailedPaymentCancelsTheBookingAndReleasesTheSeat() throws Exception {
        String customer = UUID.randomUUID().toString();
        String showtimeId = createShowtimeInCatalog("Saga: Failed");
        String bookingId = book(customer, showtimeId, "A", 2).get("id").asString();
        eventuallyPayment(customer, bookingId, p -> "PENDING".equals(p.get("status").asString()));
        assertThat(seatTaken(showtimeId, "A", 2)).isTrue();

        // "Stripe" says the card was declined -> payment.failed -> booking CANCELLED (PAYMENT_FAILED)
        assertThat(devPayment(bookingId, "fail").statusCode()).isEqualTo(200);

        JsonNode cancelled = eventuallyBooking(customer, bookingId, b -> "CANCELLED".equals(b.get("status").asString()));
        assertThat(cancelled.get("cancelReason").asString()).isEqualTo("PAYMENT_FAILED");
        assertThat(cancelled.get("paid").asBoolean()).isFalse();
        assertThat(payment(customer, bookingId).get("status").asString()).isEqualTo("FAILED");

        // the seat can be booked again
        assertThat(seatTaken(showtimeId, "A", 2)).isFalse();
        assertThat(book(UUID.randomUUID().toString(), showtimeId, "A", 2).get("status").asString())
                .isEqualTo("PENDING_PAYMENT");
    }

    @Test
    void cancellingAPaidBookingRefundsThePayment() throws Exception {
        String customer = UUID.randomUUID().toString();
        String bookingId = book(customer, createShowtimeInCatalog("Saga: Refund"), "A", 3).get("id").asString();
        eventuallyPayment(customer, bookingId, p -> "PENDING".equals(p.get("status").asString()));
        devPayment(bookingId, "succeed");
        eventuallyBooking(customer, bookingId, b -> "CONFIRMED".equals(b.get("status").asString()));

        // the customer cancels -> booking.cancelled (wasPaid = true) -> compensation: payment-service refunds
        HttpResponse<String> cancel = send(HttpRequest.newBuilder(URI.create(bookingUrl("/api/v1/bookings/" + bookingId + "/cancel")))
                .header("X-User-Id", customer)
                .POST(HttpRequest.BodyPublishers.noBody()));
        assertThat(cancel.statusCode()).as(() -> logs(cancel)).isEqualTo(200);
        assertThat(JSON.readTree(cancel.body()).get("status").asString()).isEqualTo("CANCELLED");

        eventuallyPayment(customer, bookingId, p -> "REFUNDED".equals(p.get("status").asString()));
    }

    @Test
    void cancellingBeforePaymentCancelsThePaymentAndALatePaymentIsRefunded() throws Exception {
        String customer = UUID.randomUUID().toString();
        String bookingId = book(customer, createShowtimeInCatalog("Saga: Changed mind"), "B", 1).get("id").asString();
        eventuallyPayment(customer, bookingId, p -> "PENDING".equals(p.get("status").asString()));

        HttpResponse<String> cancel = send(HttpRequest.newBuilder(URI.create(bookingUrl("/api/v1/bookings/" + bookingId + "/cancel")))
                .header("X-User-Id", customer)
                .POST(HttpRequest.BodyPublishers.noBody()));
        assertThat(cancel.statusCode()).as(() -> logs(cancel)).isEqualTo(200);

        // nothing was paid, so nothing is refunded – the payment is just cancelled
        eventuallyPayment(customer, bookingId, p -> "CANCELLED".equals(p.get("status").asString()));

        // money that still arrives for the cancelled booking (e.g. from an old Stripe tab) is given back at once,
        // and the booking stays cancelled – its seat was already released
        assertThat(devPayment(bookingId, "succeed").statusCode()).isEqualTo(200);
        eventuallyPayment(customer, bookingId, p -> "REFUNDED".equals(p.get("status").asString()));
        assertThat(booking(customer, bookingId).get("status").asString()).isEqualTo("CANCELLED");
    }

    // ---------------------------------------------------------------- booking / payment calls

    private static JsonNode book(String customer, String showtimeId, String row, int number) throws Exception {
        HttpResponse<String> created = send(HttpRequest.newBuilder(URI.create(bookingUrl("/api/v1/bookings")))
                .header("X-User-Id", customer)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("""
                        {"showtimeId":"%s","seats":[{"row":"%s","number":%d}]}
                        """.formatted(showtimeId, row, number))));
        assertThat(created.statusCode()).as(() -> logs(created)).isEqualTo(201);
        return JSON.readTree(created.body());
    }

    private static JsonNode booking(String customer, String bookingId) throws Exception {
        HttpResponse<String> response = send(HttpRequest.newBuilder(URI.create(bookingUrl("/api/v1/bookings/" + bookingId)))
                .header("X-User-Id", customer).GET());
        assertThat(response.statusCode()).as(() -> logs(response)).isEqualTo(200);
        return JSON.readTree(response.body());
    }

    /** 404 until payment-service has consumed booking.created – then the payment. Returns null while missing. */
    private static JsonNode payment(String customer, String bookingId) throws Exception {
        HttpResponse<String> response = send(HttpRequest.newBuilder(URI.create(paymentUrl("/api/v1/payments/booking/" + bookingId)))
                .header("X-User-Id", customer).GET());
        if (response.statusCode() == 404) {
            return null;
        }
        assertThat(response.statusCode()).as(() -> logs(response)).isEqualTo(200);
        return JSON.readTree(response.body());
    }

    private static HttpResponse<String> devPayment(String bookingId, String outcome) throws Exception {
        return send(HttpRequest.newBuilder(URI.create(paymentUrl("/api/v1/payments/dev/" + bookingId + "/" + outcome)))
                .POST(HttpRequest.BodyPublishers.noBody()));
    }

    private static boolean seatTaken(String showtimeId, String row, int number) throws Exception {
        HttpResponse<String> response = send(HttpRequest.newBuilder(
                URI.create(bookingUrl("/api/v1/bookings/showtimes/" + showtimeId + "/seats"))).GET());
        assertThat(response.statusCode()).as(() -> logs(response)).isEqualTo(200);
        for (JsonNode r : JSON.readTree(response.body()).get("rows")) {
            if (r.get("label").asString().equals(row)) {
                for (JsonNode seat : r.get("seats")) {
                    if (seat.get("number").asInt() == number) {
                        return seat.get("taken").asBoolean();
                    }
                }
            }
        }
        throw new AssertionError("Seat " + row + number + " not in the seat map");
    }

    private static JsonNode eventuallyPayment(String customer, String bookingId, Predicate<JsonNode> condition)
            throws Exception {
        Instant deadline = Instant.now().plus(EVENTUALLY);
        JsonNode last = null;
        while (Instant.now().isBefore(deadline)) {
            last = payment(customer, bookingId);
            if (last != null && condition.test(last)) {
                return last;
            }
            Thread.sleep(250);
        }
        return fail("Payment for booking " + bookingId + " never reached the expected state. Last: " + last
                + "\n" + serviceLogs());
    }

    private static JsonNode eventuallyBooking(String customer, String bookingId, Predicate<JsonNode> condition)
            throws Exception {
        Instant deadline = Instant.now().plus(EVENTUALLY);
        JsonNode last = null;
        while (Instant.now().isBefore(deadline)) {
            last = booking(customer, bookingId);
            if (condition.test(last)) {
                return last;
            }
            Thread.sleep(250);
        }
        return fail("Booking " + bookingId + " never reached the expected state. Last: " + last + "\n" + serviceLogs());
    }

    /** Value of e.g. bioflix_bookings{...,status="CONFIRMED"} on a Prometheus page, 0 if not there. */
    private static double metric(String url, String name, String status) throws Exception {
        String body = send(HttpRequest.newBuilder(URI.create(url)).GET()).body();
        var matcher = Pattern.compile("(?m)^" + name + "\\{[^}]*status=\"" + status + "\"[^}]*} ([0-9.eE+-]+)$")
                .matcher(body);
        return matcher.find() ? Double.parseDouble(matcher.group(1)) : 0;
    }

    // ---------------------------------------------------------------- catalog set-up (REST, as admin)

    /** A movie, a hall of its own (rows A: 3 seats, B: 1 seat) and a showtime 3 days from now. Returns its id. */
    private static String createShowtimeInCatalog(String title) throws Exception {
        String run = UUID.randomUUID().toString().substring(0, 8);

        JsonNode movie = created(catalogAdmin("/api/v1/movies", """
                {"title":"%s","slug":"saga-test-%s","description":"System test","durationMinutes":120,
                 "ageRating":"AGE_11","genres":["Drama"],"originalLanguage":"en","releaseDate":"2026-12-01",
                 "status":"NOW_SHOWING"}
                """.formatted(title, run)));

        JsonNode hall = created(catalogAdmin("/api/v1/halls", """
                {"name":"Saga Test Hall %s","cinemaName":"BioFlix Test","city":"Copenhagen","rows":[
                  {"label":"A","seats":[{"number":1,"type":"STANDARD"},{"number":2,"type":"STANDARD"},{"number":3,"type":"VIP"}]},
                  {"label":"B","seats":[{"number":1,"type":"STANDARD"}]}]}
                """.formatted(run)));

        Instant startsAt = Instant.now().plus(Duration.ofDays(3)).truncatedTo(ChronoUnit.MINUTES);
        JsonNode showtime = created(catalogAdmin("/api/v1/showtimes", """
                {"movieId":"%s","hallId":"%s","startsAt":"%s","format":"TWO_D","language":"en","subtitles":"da",
                 "prices":{"STANDARD":9500,"VIP":14500}}
                """.formatted(movie.get("id").asString(), hall.get("id").asString(), startsAt)));

        return showtime.get("id").asString();
    }

    private static JsonNode created(HttpResponse<String> response) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
        return JSON.readTree(response.body());
    }

    /** Catalog checks the X-User-* headers the gateway would normally set. */
    private static HttpResponse<String> catalogAdmin(String path, String body) throws Exception {
        return send(HttpRequest.newBuilder(URI.create(catalogUrl(path)))
                .header("X-User-Id", ADMIN_ID)
                .header("X-User-Role", "ADMIN")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)));
    }

    // ---------------------------------------------------------------- helpers

    private static String bookingUrl(String path) {
        return "http://" + bookingService.getHost() + ":" + bookingService.getMappedPort(8083) + path;
    }

    private static String paymentUrl(String path) {
        return "http://" + paymentService.getHost() + ":" + paymentService.getMappedPort(8084) + path;
    }

    private static String catalogUrl(String path) {
        return "http://" + catalogService.getHost() + ":" + catalogService.getMappedPort(8082) + path;
    }

    private static HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
        return HTTP.send(request.timeout(Duration.ofSeconds(30)).build(), HttpResponse.BodyHandlers.ofString());
    }

    /** Failure message with the response and both service logs, so a CI failure can be understood. */
    private static String logs(HttpResponse<String> response) {
        return "response: " + response.body() + "\n" + serviceLogs();
    }

    private static String serviceLogs() {
        return "===== booking-service log =====\n" + bookingService.getLogs()
                + "\n===== payment-service log =====\n" + paymentService.getLogs();
    }

    /** Builds the service's own Dockerfile; the image is kept so Docker's layer cache speeds up the next run. */
    private static ImageFromDockerfile image(String name, String directory) {
        return new ImageFromDockerfile("bioflix-" + name + ":system-test", false)
                .withFileFromPath(".", Path.of(directory).toAbsolutePath().normalize());
    }
}
