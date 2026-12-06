package bioflix.systemtest;

import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.ConnectionFactory;
import com.rabbitmq.client.GetResponse;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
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
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

/**
 * System-level test of the ticket part of the purchase: the real booking-service, payment-service and
 * ticket-service images run together with their own databases and one RabbitMQ. catalog-service (with MongoDB)
 * is there because booking-service gets the showtime and prices from it over gRPC.
 * <p>
 * The services never call each other directly:
 * <pre>
 *   booking --booking.created-->   payment  (PENDING)  --payment.completed--> booking (CONFIRMED)
 *   booking --booking.confirmed--> ticket   (one VALID ticket per seat)  --ticket.issued--> (notification)
 *   booking --booking.cancelled--> ticket   (VALID tickets become VOID = compensation)
 * </pre>
 * The test plays the door scanner with the qrToken from the ticket.issued event, which it reads from its own
 * queue on cinema.events – the same message notification-service gets.
 * Everything is asynchronous, so the test polls until the expected state is reached (eventual consistency).
 */
@Testcontainers
class BookingTicketCooperationTest {

    private static final Duration STARTUP = Duration.ofMinutes(5);
    private static final Duration EVENTUALLY = Duration.ofSeconds(30);
    private static final String ADMIN_ID = "00000000-0000-4000-8000-000000000001";
    private static final String TICKET_ISSUED_QUEUE = "system-test.ticket.issued";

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
    static GenericContainer<?> ticketMongo = new GenericContainer<>("mongo:7.0")
            .withNetwork(NETWORK).withNetworkAliases("ticket-mongo")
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

    @Container
    static GenericContainer<?> ticketService = new GenericContainer<>(image("ticket-service", "../Ticket-Service-main"))
            .withNetwork(NETWORK)
            .withEnv("MONGO_HOST", "ticket-mongo")
            .withEnv("RABBITMQ_HOST", "rabbitmq")
            .withEnv("APP_OUTBOX_POLL_INTERVAL", "200ms")
            .withExposedPorts(8085)
            .waitingFor(Wait.forHttp("/actuator/health").forPort(8085).withStartupTimeout(STARTUP))
            .dependsOn(rabbit, ticketMongo);

    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static Connection connection;
    private static Channel channel;

    /** Our own queue on cinema.events, so the test sees every ticket.issued that ticket-service publishes. */
    @BeforeAll
    static void listenForTicketIssued() throws Exception {
        ConnectionFactory factory = new ConnectionFactory();
        factory.setHost(rabbit.getHost());
        factory.setPort(rabbit.getAmqpPort());
        connection = factory.newConnection();
        channel = connection.createChannel();
        channel.exchangeDeclare("cinema.events", "topic", true);   // same settings as the services declare
        // exclusive: only this connection uses it and RabbitMQ deletes it when the test disconnects
        channel.queueDeclare(TICKET_ISSUED_QUEUE, false, true, true, null);
        channel.queueBind(TICKET_ISSUED_QUEUE, "cinema.events", "ticket.issued");
    }

    @AfterAll
    static void closeRabbit() throws Exception {
        if (connection != null) {
            connection.close();
        }
    }

    // ---------------------------------------------------------------- tests

    @Test
    void aPaidBookingGetsOneValidTicketPerSeatAndTheTicketCanBeScannedOnce() throws Exception {
        // Arrange – a customer books two seats and pays
        String customer = UUID.randomUUID().toString();
        String showtimeId = createShowtimeInCatalog("Tickets: Paid");
        String bookingId = book(customer, showtimeId, "A", 1, 2).get("id").asString();
        pay(customer, bookingId);

        // Act – booking.confirmed reaches ticket-service
        JsonNode tickets = eventuallyTickets(customer, bookingId, t -> t.size() == 2);

        // Assert – one VALID ticket per booked seat, with the movie snapshot from the booking
        assertThat(tickets).allSatisfy(t -> {
            assertThat(t.get("status").asString()).isEqualTo("VALID");
            assertThat(t.get("showtimeId").asString()).isEqualTo(showtimeId);
            assertThat(t.get("movieTitle").asString()).isEqualTo("Tickets: Paid");
            assertThat(t.get("ticketNumber").asString()).matches("TK-[2-9A-HJ-NP-Z]{4}-[2-9A-HJ-NP-Z]{4}");
        });
        assertThat(tickets).extracting(t -> t.get("seat").get("row").asString() + t.get("seat").get("number").asInt())
                .containsExactly("A1", "A2");

        // ticket.issued went out on the broker with a qrToken per ticket (what notification-service e-mails)
        JsonNode issued = eventuallyTicketIssued(bookingId);
        assertThat(issued.get("correlationId").asString()).isEqualTo(bookingId);
        assertThat(issued.get("data").get("tickets")).hasSize(2);

        // the QR image is served for the ticket
        HttpResponse<String> qr = ticketGet(customer, "/api/v1/tickets/" + tickets.get(0).get("id").asString() + "/qr");
        assertThat(qr.statusCode()).isEqualTo(200);
        assertThat(qr.headers().firstValue("Content-Type")).hasValue("image/png");

        // the door scanner accepts the token once
        String qrToken = issued.get("data").get("tickets").get(0).get("qrToken").asString();
        HttpResponse<String> firstScan = scan(qrToken, showtimeId);
        assertThat(firstScan.statusCode()).as(() -> logs(firstScan)).isEqualTo(200);
        assertThat(JSON.readTree(firstScan.body()).get("status").asString()).isEqualTo("SCANNED");
        assertThat(scan(qrToken, showtimeId).statusCode()).isEqualTo(409);

        // one correlationId (= bookingId) in the logs of booking-service and ticket-service
        assertThat(bookingService.getLogs()).contains(bookingId);
        assertThat(ticketService.getLogs()).contains("[corr=" + bookingId);
    }

    @Test
    void cancellingAPaidBookingVoidsItsTicketsAndTheSeatCanBeTicketedAgain() throws Exception {
        // Arrange – a confirmed booking with a ticket
        String customer = UUID.randomUUID().toString();
        String showtimeId = createShowtimeInCatalog("Tickets: Cancelled");
        String bookingId = book(customer, showtimeId, "A", 3).get("id").asString();
        pay(customer, bookingId);
        eventuallyTickets(customer, bookingId, t -> t.size() == 1);

        // Act – the customer cancels: booking.cancelled -> ticket-service voids the ticket (compensation)
        HttpResponse<String> cancel = send(HttpRequest.newBuilder(URI.create(bookingUrl("/api/v1/bookings/" + bookingId + "/cancel")))
                .header("X-User-Id", customer)
                .POST(HttpRequest.BodyPublishers.noBody()));
        assertThat(cancel.statusCode()).as(() -> logs(cancel)).isEqualTo(200);

        // Assert – the ticket is VOID
        eventuallyTickets(customer, bookingId, t -> t.size() == 1 && "VOID".equals(t.get(0).get("status").asString()));

        // ... and another customer can book the same seat and gets a new VALID ticket for it
        String other = UUID.randomUUID().toString();
        String newBookingId = book(other, showtimeId, "A", 3).get("id").asString();
        pay(other, newBookingId);
        JsonNode newTickets = eventuallyTickets(other, newBookingId, t -> t.size() == 1);
        assertThat(newTickets.get(0).get("status").asString()).isEqualTo("VALID");
        assertThat(newTickets.get(0).get("seat").get("number").asInt()).isEqualTo(3);
    }

    @Test
    void anUnpaidBookingGetsNoTickets() throws Exception {
        // Arrange
        String customer = UUID.randomUUID().toString();
        String bookingId = book(customer, createShowtimeInCatalog("Tickets: Unpaid"), "B", 1).get("id").asString();
        eventuallyPayment(customer, bookingId, p -> "PENDING".equals(p.get("status").asString()));

        // Act – the card is declined: payment.failed -> booking CANCELLED, booking.confirmed is never sent
        assertThat(devPayment(bookingId, "fail").statusCode()).isEqualTo(200);
        eventuallyBooking(customer, bookingId, b -> "CANCELLED".equals(b.get("status").asString()));

        // Assert – ticket-service has handled the cancellation and issued nothing
        Thread.sleep(2_000);   // give a wrong booking.confirmed time to arrive, if one were sent
        HttpResponse<String> tickets = ticketGet(customer, "/api/v1/tickets/booking/" + bookingId);
        assertThat(tickets.statusCode()).isEqualTo(200);
        assertThat(JSON.readTree(tickets.body())).isEmpty();
    }

    // ---------------------------------------------------------------- ticket calls

    private static HttpResponse<String> ticketGet(String customer, String path) throws Exception {
        return send(HttpRequest.newBuilder(URI.create(ticketUrl(path)))
                .header("X-User-Id", customer).header("X-User-Role", "CUSTOMER").GET());
    }

    private static HttpResponse<String> scan(String qrToken, String showtimeId) throws Exception {
        return send(HttpRequest.newBuilder(URI.create(ticketUrl("/api/v1/tickets/scan")))
                .header("X-User-Id", ADMIN_ID).header("X-User-Role", "ADMIN")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("""
                        {"qrToken":"%s","showtimeId":"%s"}
                        """.formatted(qrToken, showtimeId))));
    }

    private static JsonNode eventuallyTickets(String customer, String bookingId, Predicate<JsonNode> condition)
            throws Exception {
        Instant deadline = Instant.now().plus(EVENTUALLY);
        JsonNode last = null;
        while (Instant.now().isBefore(deadline)) {
            HttpResponse<String> response = ticketGet(customer, "/api/v1/tickets/booking/" + bookingId);
            assertThat(response.statusCode()).as(() -> logs(response)).isEqualTo(200);
            last = JSON.readTree(response.body());
            if (condition.test(last)) {
                return last;
            }
            Thread.sleep(250);
        }
        return fail("Tickets for booking " + bookingId + " never reached the expected state. Last: " + last
                + "\n" + serviceLogs());
    }

    /** Reads our ticket.issued queue until the event for this booking turns up (other tests' events are skipped). */
    private static JsonNode eventuallyTicketIssued(String bookingId) throws Exception {
        Instant deadline = Instant.now().plus(EVENTUALLY);
        while (Instant.now().isBefore(deadline)) {
            GetResponse message = channel.basicGet(TICKET_ISSUED_QUEUE, true);
            if (message == null) {
                Thread.sleep(250);
                continue;
            }
            JsonNode event = JSON.readTree(new String(message.getBody(), StandardCharsets.UTF_8));
            if (bookingId.equals(event.get("data").get("bookingId").asString())) {
                return event;
            }
        }
        return fail("No ticket.issued for booking " + bookingId + "\n" + serviceLogs());
    }

    // ---------------------------------------------------------------- booking / payment calls

    private static JsonNode book(String customer, String showtimeId, String row, int... numbers) throws Exception {
        String seats = String.join(",", java.util.Arrays.stream(numbers)
                .mapToObj(n -> "{\"row\":\"%s\",\"number\":%d}".formatted(row, n)).toList());
        HttpResponse<String> created = send(HttpRequest.newBuilder(URI.create(bookingUrl("/api/v1/bookings")))
                .header("X-User-Id", customer)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("""
                        {"showtimeId":"%s","seats":[%s]}
                        """.formatted(showtimeId, seats))));
        assertThat(created.statusCode()).as(() -> logs(created)).isEqualTo(201);
        return JSON.readTree(created.body());
    }

    /** Waits for the pending payment, lets "Stripe" succeed and waits until the booking is CONFIRMED. */
    private static void pay(String customer, String bookingId) throws Exception {
        eventuallyPayment(customer, bookingId, p -> "PENDING".equals(p.get("status").asString()));
        assertThat(devPayment(bookingId, "succeed").statusCode()).isEqualTo(200);
        eventuallyBooking(customer, bookingId, b -> "CONFIRMED".equals(b.get("status").asString()));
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

    // ---------------------------------------------------------------- catalog set-up (REST, as admin)

    /** A movie, a hall of its own (rows A: 3 seats, B: 1 seat) and a showtime 3 days from now. Returns its id. */
    private static String createShowtimeInCatalog(String title) throws Exception {
        String run = UUID.randomUUID().toString().substring(0, 8);

        JsonNode movie = created(catalogAdmin("/api/v1/movies", """
                {"title":"%s","slug":"ticket-test-%s","description":"System test","durationMinutes":120,
                 "ageRating":"AGE_11","genres":["Drama"],"originalLanguage":"en","releaseDate":"2026-12-01",
                 "status":"NOW_SHOWING"}
                """.formatted(title, run)));

        JsonNode hall = created(catalogAdmin("/api/v1/halls", """
                {"name":"Ticket Test Hall %s","cinemaName":"BioFlix Test","city":"Copenhagen","rows":[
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

    private static String ticketUrl(String path) {
        return "http://" + ticketService.getHost() + ":" + ticketService.getMappedPort(8085) + path;
    }

    private static String catalogUrl(String path) {
        return "http://" + catalogService.getHost() + ":" + catalogService.getMappedPort(8082) + path;
    }

    private static HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
        return HTTP.send(request.timeout(Duration.ofSeconds(30)).build(), HttpResponse.BodyHandlers.ofString());
    }

    /** Failure message with the response and the service logs, so a CI failure can be understood. */
    private static String logs(HttpResponse<String> response) {
        return "response: " + response.body() + "\n" + serviceLogs();
    }

    private static String serviceLogs() {
        return List.of(
                "===== booking-service log =====\n" + bookingService.getLogs(),
                "===== ticket-service log =====\n" + ticketService.getLogs()).toString();
    }

    /** Builds the service's own Dockerfile; the image is kept so Docker's layer cache speeds up the next run. */
    private static ImageFromDockerfile image(String name, String directory) {
        return new ImageFromDockerfile("bioflix-" + name + ":system-test", false)
                .withFileFromPath(".", Path.of(directory).toAbsolutePath().normalize());
    }
}
