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
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * System-level cooperation test: the real booking-service and catalog-service images (built from their
 * Dockerfiles) run together, each with its own database (PostgreSQL / MongoDB), plus the RabbitMQ that
 * booking-service publishes its events to.
 * <p>
 * booking-service calls catalog-service synchronously over gRPC ({@code CatalogService.GetShowtime}) for the
 * seat map, seat types and prices. The test sets up data in catalog over its REST API (as an admin), acts on
 * booking-service over HTTP, and checks that booking used catalog's data – nothing about catalog is mocked.
 */
@Testcontainers
class BookingCatalogCooperationTest {

    private static final Duration STARTUP = Duration.ofMinutes(5);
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
            // the real gRPC call to the catalog container
            .withEnv("CATALOG_GRPC_HOST", "catalog-service")
            .withEnv("CATALOG_GRPC_PORT", "9090")
            // no showtime cache in booking, so every step really goes to catalog over gRPC
            .withEnv("SPRING_CACHE_TYPE", "none")
            // booking waits 2 s for catalog in production. The very first gRPC call to a cold container on a busy
            // machine or CI runner can take longer, so the test allows more - it checks cooperation, not speed.
            .withEnv("APP_CATALOG_TIMEOUT", "10s")
            .withExposedPorts(8083)
            .waitingFor(Wait.forHttp("/actuator/health").forPort(8083).withStartupTimeout(STARTUP))
            .dependsOn(rabbit, bookingDb, catalogService);

    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final JsonMapper JSON = JsonMapper.builder().build();

    // ---------------------------------------------------------------- tests

    @Test
    void bookingShowsTheSeatMapAndPricesFromCatalog() throws Exception {
        CatalogShowtime show = createShowtimeInCatalog("Dune");

        HttpResponse<String> response = get(bookingUrl("/api/v1/bookings/showtimes/" + show.showtimeId() + "/seats"));

        assertThat(response.statusCode()).as(() -> logs(response)).isEqualTo(200);
        JsonNode seatMap = JSON.readTree(response.body());
        assertThat(seatMap.get("movieTitle").asString()).isEqualTo("Dune");
        assertThat(seatMap.get("hallName").asString()).isEqualTo(show.hallName());
        assertThat(seatMap.get("currency").asString()).isEqualTo("DKK");
        assertThat(seatMap.get("prices").get("STANDARD").asInt()).isEqualTo(9500);
        assertThat(seatMap.get("prices").get("VIP").asInt()).isEqualTo(14500);

        // the hall layout created in catalog: row A = 2 standard + 1 VIP, row B = 1 wheelchair; nothing taken yet
        JsonNode rows = seatMap.get("rows");
        assertThat(rows).hasSize(2);
        assertThat(rows.get(0).get("label").asString()).isEqualTo("A");
        assertThat(rows.get(0).get("seats")).hasSize(3);
        assertThat(rows.get(0).get("seats").get(2).get("type").asString()).isEqualTo("VIP");
        assertThat(rows.get(1).get("seats").get(0).get("type").asString()).isEqualTo("WHEELCHAIR");
        rows.forEach(row -> row.get("seats").forEach(seat -> assertThat(seat.get("taken").asBoolean()).isFalse()));
    }

    @Test
    void bookingUsesCatalogsSeatTypesAndPricesNotTheClients() throws Exception {
        CatalogShowtime show = createShowtimeInCatalog("Paper Moons");
        String customer = UUID.randomUUID().toString();

        // the client only says which seats – seat type and price must come from catalog
        HttpResponse<String> created = post(bookingUrl("/api/v1/bookings"), customer, """
                {"showtimeId":"%s","seats":[{"row":"A","number":1},{"row":"A","number":3}]}
                """.formatted(show.showtimeId()));

        assertThat(created.statusCode()).as(() -> logs(created)).isEqualTo(201);
        JsonNode booking = JSON.readTree(created.body());
        assertThat(booking.get("status").asString()).isEqualTo("PENDING_PAYMENT");
        assertThat(booking.get("movieTitle").asString()).isEqualTo("Paper Moons");
        assertThat(booking.get("hallName").asString()).isEqualTo(show.hallName());
        assertThat(Instant.parse(booking.get("startsAt").asString())).isEqualTo(show.startsAt());
        assertThat(booking.get("totalAmount").asInt()).isEqualTo(9500 + 14500);
        assertThat(seatTypes(booking)).containsExactlyInAnyOrder("STANDARD", "VIP");

        // booking now marks the seats as taken on catalog's seat map
        JsonNode seatMap = JSON.readTree(get(bookingUrl("/api/v1/bookings/showtimes/" + show.showtimeId() + "/seats")).body());
        JsonNode rowA = seatMap.get("rows").get(0).get("seats");
        assertThat(rowA.get(0).get("taken").asBoolean()).isTrue();
        assertThat(rowA.get(1).get("taken").asBoolean()).isFalse();
        assertThat(rowA.get(2).get("taken").asBoolean()).isTrue();
    }

    @Test
    void aShowtimeCatalogDoesNotKnowIsNotFoundInBooking() throws Exception {
        String unknown = "000000000000000000000000";

        HttpResponse<String> seatMap = get(bookingUrl("/api/v1/bookings/showtimes/" + unknown + "/seats"));
        HttpResponse<String> booking = post(bookingUrl("/api/v1/bookings"), UUID.randomUUID().toString(), """
                {"showtimeId":"%s","seats":[{"row":"A","number":1}]}
                """.formatted(unknown));

        // catalog answers gRPC NOT_FOUND, booking turns it into 404 (not 503 – catalog is up)
        assertThat(seatMap.statusCode()).as(() -> logs(seatMap)).isEqualTo(404);
        assertThat(booking.statusCode()).as(() -> logs(booking)).isEqualTo(404);
    }

    @Test
    void aShowtimeCancelledInCatalogCannotBeBookedButStaysReadableAfterTheMovieIsDeleted() throws Exception {
        CatalogShowtime show = createShowtimeInCatalog("The Last Reel");

        HttpResponse<String> cancelled = catalogAdmin("POST", "/api/v1/showtimes/" + show.showtimeId() + "/cancel", null);
        assertThat(cancelled.statusCode()).as(cancelled.body()).isEqualTo(200);

        // booking reads the status from catalog and refuses the booking
        HttpResponse<String> booking = post(bookingUrl("/api/v1/bookings"), UUID.randomUUID().toString(), """
                {"showtimeId":"%s","seats":[{"row":"A","number":1}]}
                """.formatted(show.showtimeId()));
        assertThat(booking.statusCode()).as(() -> logs(booking)).isEqualTo(409);
        assertThat(booking.body()).contains("cancelled");

        // deleting the movie in catalog only sets a tombstone, so the old showtime still resolves in booking
        HttpResponse<String> deleted = catalogAdmin("DELETE", "/api/v1/movies/" + show.movieId(), null);
        assertThat(deleted.statusCode()).as(deleted.body()).isEqualTo(204);
        assertThat(get(catalogUrl("/api/v1/movies/" + show.movieId())).statusCode()).isEqualTo(404);

        HttpResponse<String> seatMap = get(bookingUrl("/api/v1/bookings/showtimes/" + show.showtimeId() + "/seats"));
        assertThat(seatMap.statusCode()).as(() -> logs(seatMap)).isEqualTo(200);
        assertThat(JSON.readTree(seatMap.body()).get("movieTitle").asString()).isEqualTo("The Last Reel");
    }

    @Test
    void bookingsCorrelationIdReachesCatalogsLogOverGrpc() throws Exception {
        CatalogShowtime show = createShowtimeInCatalog("Followed Through");
        String correlationId = "systemtest-" + UUID.randomUUID();

        HttpResponse<String> response = send(HttpRequest.newBuilder(
                        URI.create(bookingUrl("/api/v1/bookings/showtimes/" + show.showtimeId() + "/seats")))
                .header("X-Correlation-Id", correlationId)
                .GET());
        assertThat(response.statusCode()).as(() -> logs(response)).isEqualTo(200);

        // booking sends the id as gRPC metadata x-correlation-id; catalog logs its GetShowtime line with it.
        // Catalog writes that line right after answering, so wait briefly for it to appear.
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(catalogService.getLogs().lines()
                        .filter(line -> line.contains("gRPC GetShowtime showtimeId=" + show.showtimeId())))
                        .as(() -> logs(response))
                        .anyMatch(line -> line.contains(correlationId)));
    }

    // ---------------------------------------------------------------- catalog set-up (REST, as admin)

    private record CatalogShowtime(String movieId, String hallName, String showtimeId, Instant startsAt) {
    }

    /** Creates a movie, a hall of its own (so showtimes never overlap) and a showtime 3 days from now. */
    private CatalogShowtime createShowtimeInCatalog(String title) throws Exception {
        String run = UUID.randomUUID().toString().substring(0, 8);

        JsonNode movie = created(catalogAdmin("POST", "/api/v1/movies", """
                {"title":"%s","slug":"system-test-%s","description":"System test","durationMinutes":120,
                 "ageRating":"AGE_11","genres":["Drama"],"originalLanguage":"en","releaseDate":"2026-12-01",
                 "status":"NOW_SHOWING"}
                """.formatted(title, run)));

        String hallName = "System Test Hall " + run;
        JsonNode hall = created(catalogAdmin("POST", "/api/v1/halls", """
                {"name":"%s","cinemaName":"BioFlix Test","city":"Copenhagen","rows":[
                  {"label":"A","seats":[{"number":1,"type":"STANDARD"},{"number":2,"type":"STANDARD"},{"number":3,"type":"VIP"}]},
                  {"label":"B","seats":[{"number":1,"type":"WHEELCHAIR"}]}]}
                """.formatted(hallName)));

        Instant startsAt = Instant.now().plus(Duration.ofDays(3)).truncatedTo(ChronoUnit.MINUTES);
        JsonNode showtime = created(catalogAdmin("POST", "/api/v1/showtimes", """
                {"movieId":"%s","hallId":"%s","startsAt":"%s","format":"TWO_D","language":"en","subtitles":"da",
                 "prices":{"STANDARD":9500,"VIP":14500,"WHEELCHAIR":9500}}
                """.formatted(movie.get("id").asString(), hall.get("id").asString(), startsAt)));

        return new CatalogShowtime(movie.get("id").asString(), hallName, showtime.get("id").asString(), startsAt);
    }

    private static JsonNode created(HttpResponse<String> response) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
        return JSON.readTree(response.body());
    }

    /** Catalog checks the X-User-* headers the gateway would normally set. */
    private static HttpResponse<String> catalogAdmin(String method, String path, String body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(catalogUrl(path)))
                .header("X-User-Id", ADMIN_ID)
                .header("X-User-Role", "ADMIN")
                .header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return send(request);
    }

    // ---------------------------------------------------------------- helpers

    private static List<String> seatTypes(JsonNode booking) {
        List<String> types = new ArrayList<>();
        booking.get("seats").forEach(seat -> types.add(seat.get("type").asString()));
        return types;
    }

    private static String bookingUrl(String path) {
        return "http://" + bookingService.getHost() + ":" + bookingService.getMappedPort(8083) + path;
    }

    private static String catalogUrl(String path) {
        return "http://" + catalogService.getHost() + ":" + catalogService.getMappedPort(8082) + path;
    }

    private static HttpResponse<String> get(String url) throws Exception {
        return send(HttpRequest.newBuilder(URI.create(url)).GET());
    }

    private static HttpResponse<String> post(String url, String userId, String body) throws Exception {
        return send(HttpRequest.newBuilder(URI.create(url))
                .header("X-User-Id", userId)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)));
    }

    private static HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
        return HTTP.send(request.timeout(Duration.ofSeconds(30)).build(), HttpResponse.BodyHandlers.ofString());
    }

    /** Failure message with the response and both service logs, so a CI failure can be understood. */
    private static String logs(HttpResponse<String> response) {
        return "response: " + response.body()
                + "\n===== booking-service log =====\n" + bookingService.getLogs()
                + "\n===== catalog-service log =====\n" + catalogService.getLogs();
    }

    /** Builds the service's own Dockerfile; the image is kept so Docker's layer cache speeds up the next run. */
    private static ImageFromDockerfile image(String name, String directory) {
        return new ImageFromDockerfile("bioflix-" + name + ":system-test", false)
                .withFileFromPath(".", Path.of(directory).toAbsolutePath().normalize());
    }
}
