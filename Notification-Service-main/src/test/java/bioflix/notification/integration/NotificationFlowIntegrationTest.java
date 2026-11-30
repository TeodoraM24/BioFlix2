package bioflix.notification.integration;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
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
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Real Postgres, RabbitMQ and Mailpit in Docker. Events are published to cinema.events exactly as the other
 * services send them, and the e-mails are read back from Mailpit's API.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@TestPropertySource(properties = {
        "spring.rabbitmq.listener.simple.retry.initial-interval=300ms",
        "spring.rabbitmq.listener.simple.retry.multiplier=1",
        "spring.rabbitmq.listener.simple.retry.max-retries=6",
        "management.prometheus.metrics.export.enabled=true"
})
class NotificationFlowIntegrationTest {

    private static final String EXCHANGE = "cinema.events";
    private static final String DLQ = "notification-service.events.dlq";
    private static final Duration WAIT = Duration.ofSeconds(20);

    @Container @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    @Container @ServiceConnection
    static RabbitMQContainer rabbit = new RabbitMQContainer("rabbitmq:4-management-alpine");

    @Container
    static GenericContainer<?> mailpit = new GenericContainer<>("axllent/mailpit:v1.27")
            .withExposedPorts(1025, 8025)
            .waitingFor(Wait.forHttp("/api/v1/info").forPort(8025));

    @DynamicPropertySource
    static void mail(DynamicPropertyRegistry registry) {
        registry.add("spring.mail.host", mailpit::getHost);
        registry.add("spring.mail.port", () -> mailpit.getMappedPort(1025));
    }

    @Autowired RabbitTemplate rabbitTemplate;
    @Autowired JdbcTemplate jdbc;
    @Autowired JsonMapper jsonMapper;
    @Autowired MockMvc mvc;

    private final HttpClient http = HttpClient.newHttpClient();

    // ---------------------------------------------------------------- happy paths

    @Test
    void userRegisteredSendsWelcomeEmailAndLogsIt() {
        UUID user = UUID.randomUUID();
        String email = mailbox();

        publish("user.registered", UUID.randomUUID(), userData(user, email, "Anna Hansen"));

        JsonNode mail = awaitMail(email, "Velkommen til BioFlix");
        assertThat(mail.get("From").get("Address").asString()).isEqualTo("no-reply@bioflix.local");
        await().atMost(WAIT).untilAsserted(() -> assertThat(statusOf(user, "WELCOME")).isEqualTo("SENT"));
        assertThat(jdbc.queryForObject("SELECT email FROM recipients WHERE user_id = ?", String.class, user))
                .isEqualTo(email);
    }

    @Test
    void ticketEmailHasOneQrCodePerTicket() {
        UUID user = UUID.randomUUID();
        String email = mailbox();
        publish("user.registered", UUID.randomUUID(), userData(user, email, "Anna"));
        awaitMail(email, "Velkommen til BioFlix");

        publish("ticket.issued", UUID.randomUUID(), """
                {"bookingId":"b-1","userId":"%s","movieTitle":"Dune","tickets":[
                  {"ticketNumber":"T-1","row":"F","number":7,"qrToken":"signed-1"},
                  {"ticketNumber":"T-2","row":"F","number":8,"qrToken":"signed-2"}]}
                """.formatted(user));

        JsonNode mail = awaitMail(email, "Dine billetter – Dune");
        assertThat(mail.get("Attachments").asInt()).isEqualTo(2);
    }

    // ---------------------------------------------------------------- idempotence

    @Test
    void sameEventDeliveredTwiceSendsOneEmail() throws Exception {
        UUID user = UUID.randomUUID();
        String email = mailbox();
        UUID eventId = UUID.randomUUID();

        publish("user.registered", eventId, userData(user, email, "Anna"));
        publish("user.registered", eventId, userData(user, email, "Anna"));

        awaitMail(email, "Velkommen til BioFlix");
        Thread.sleep(1500);
        assertThat(mailsTo(email)).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM notifications WHERE trigger_event_id = ?",
                Integer.class, eventId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM processed_events WHERE event_id = ?",
                Integer.class, eventId)).isEqualTo(1);
    }

    // ---------------------------------------------------------------- ordering and tombstones

    @Test
    void bookingThatArrivesBeforeTheUserIsDeliveredAfterARetry() throws Exception {
        UUID user = UUID.randomUUID();
        String email = mailbox();

        publish("booking.confirmed", UUID.randomUUID(), bookingData(user));
        Thread.sleep(500);
        publish("user.registered", UUID.randomUUID(), userData(user, email, "Anna"));

        JsonNode mail = awaitMail(email, "Din bestilling er bekræftet – Dune");
        assertThat(mail).isNotNull();
        assertThat(statusOf(user, "BOOKING_CONFIRMED")).isEqualTo("SENT");
    }

    @Test
    void deletedUserGetsNoMoreEmails() throws Exception {
        UUID user = UUID.randomUUID();
        String email = mailbox();
        publish("user.registered", UUID.randomUUID(), userData(user, email, "Anna"));
        awaitMail(email, "Velkommen til BioFlix");

        publish("user.deleted", UUID.randomUUID(), "{\"userId\":\"%s\"}".formatted(user));
        await().atMost(WAIT).until(() -> Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT deleted FROM recipients WHERE user_id = ?", Boolean.class, user)));

        UUID booking = UUID.randomUUID();
        publish("booking.confirmed", booking, bookingData(user));
        await().atMost(WAIT).until(() -> processed(booking));
        Thread.sleep(500);

        assertThat(mailsTo(email)).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT email FROM recipients WHERE user_id = ?", String.class, user)).isNull();
    }

    // ---------------------------------------------------------------- failures end in the dead-letter queue

    @Test
    void invalidMessageGoesStraightToTheDeadLetterQueue() {
        String marker = "not-json-" + UUID.randomUUID();
        rabbitTemplate.send(EXCHANGE, "booking.confirmed", message(marker, null));

        assertThat(awaitDeadLetter(marker)).isNotNull();
    }

    @Test
    void newerEnvelopeVersionGoesToTheDeadLetterQueue() {
        UUID eventId = UUID.randomUUID();
        rabbitTemplate.send(EXCHANGE, "user.registered", message("""
                {"eventId":"%s","type":"user.registered","version":2,"data":{}}
                """.formatted(eventId), eventId));

        assertThat(awaitDeadLetter(eventId.toString())).isNotNull();
        assertThat(processed(eventId)).isFalse();
    }

    @Test
    void userThatNeverRegistersEndsInTheDeadLetterQueueAfterRetries() {
        UUID eventId = UUID.randomUUID();

        publish("booking.confirmed", eventId, bookingData(UUID.randomUUID()));

        assertThat(awaitDeadLetter(eventId.toString())).isNotNull();
        assertThat(processed(eventId)).isFalse();
    }

    // ---------------------------------------------------------------- REST read side + header checks

    @Test
    void notificationLogIsReadableByTheOwnerAndAdmins() throws Exception {
        UUID user = UUID.randomUUID();
        String email = mailbox();
        publish("user.registered", UUID.randomUUID(), userData(user, email, "Anna"));
        await().atMost(WAIT).until(() -> "SENT".equals(statusOf(user, "WELCOME")));

        mvc.perform(get("/api/v1/notifications/me").header("X-User-Id", user.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].template").value("WELCOME"))
                .andExpect(jsonPath("$[0].status").value("SENT"));
        mvc.perform(get("/api/v1/notifications/me")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/notifications").header("X-User-Id", user.toString())
                        .header("X-User-Role", "CUSTOMER"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/notifications/users/" + user).header("X-User-Role", "ADMIN"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].recipient").value(email));
    }

    // ---------------------------------------------------------------- versioning and documentation

    @Test
    void unversionedPathIsGone() throws Exception {
        mvc.perform(get("/api/notifications/me").header("X-User-Id", UUID.randomUUID().toString()))
                .andExpect(status().isNotFound());
    }

    @Test
    void openApiDocumentDescribesTheV1Endpoints() throws Exception {
        mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.info.version").value("v1"))
                .andExpect(jsonPath("$.paths['/api/v1/notifications/me']").exists());
    }

    @Test
    void schemaIsCreatedByFlyway() {
        assertThat(jdbc.queryForList("SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank",
                String.class)).containsExactly("1", "2");
    }

    // ---------------------------------------------------------------- monitoring

    @Test
    void prometheusMetricsCountSentEmails() throws Exception {
        UUID user = UUID.randomUUID();
        String email = mailbox();
        publish("user.registered", UUID.randomUUID(), userData(user, email, "Anna"));
        awaitMail(email, "Velkommen til BioFlix");

        await().atMost(WAIT).untilAsserted(() -> assertThat(mvc.perform(get("/actuator/prometheus"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString())
                .containsPattern("bioflix_notifications_total\\{[^}]*outcome=\"sent\"[^}]*template=\"WELCOME\"[^}]*} [1-9]")
                .contains("application=\"notification-service\"")
                .contains("rabbitmq_"));
    }

    // ---------------------------------------------------------------- helpers

    private void publish(String type, UUID eventId, String data) {
        String envelope = """
                {"eventId":"%s","type":"%s","version":1,"occurredAt":"%s","producer":"test",
                 "correlationId":"corr-%s","data":%s}
                """.formatted(eventId, type, java.time.Instant.now(), eventId, data);
        rabbitTemplate.send(EXCHANGE, type, message(envelope, eventId));
    }

    private static Message message(String body, UUID eventId) {
        MessageProperties properties = new MessageProperties();
        properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        if (eventId != null) {
            properties.setMessageId(eventId.toString());
        }
        return new Message(body.getBytes(StandardCharsets.UTF_8), properties);
    }

    private static String userData(UUID user, String email, String name) {
        return """
                {"userId":"%s","email":"%s","fullName":"%s"}
                """.formatted(user, email, name);
    }

    private static String bookingData(UUID user) {
        return """
                {"bookingId":"b-1","userId":"%s","movieTitle":"Dune","hallName":"Sal 1",
                 "startsAt":"2026-12-01T19:00:00Z","seats":[{"row":"F","number":7,"price":15500}]}
                """.formatted(user);
    }

    private static String mailbox() {
        return "user-" + UUID.randomUUID().toString().substring(0, 8) + "@example.com";
    }

    private String statusOf(UUID user, String template) {
        List<String> rows = jdbc.queryForList(
                "SELECT status FROM notifications WHERE user_id = ? AND template = ?", String.class, user, template);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private boolean processed(UUID eventId) {
        return jdbc.queryForObject("SELECT count(*) FROM processed_events WHERE event_id = ?",
                Integer.class, eventId) > 0;
    }

    private Message awaitDeadLetter(String marker) {
        Message[] found = new Message[1];
        await().atMost(WAIT).until(() -> {
            Message message = rabbitTemplate.receive(DLQ, 500);
            if (message != null && new String(message.getBody(), StandardCharsets.UTF_8).contains(marker)) {
                found[0] = message;
                return true;
            }
            return false;
        });
        return found[0];
    }

    private JsonNode awaitMail(String to, String subject) {
        JsonNode[] found = new JsonNode[1];
        await().atMost(WAIT).until(() -> {
            for (JsonNode mail : mailsTo(to)) {
                if (subject.equals(mail.get("Subject").asString())) {
                    found[0] = mail;
                    return true;
                }
            }
            return false;
        });
        return found[0];
    }

    private List<JsonNode> mailsTo(String to) throws Exception {
        URI uri = URI.create("http://" + mailpit.getHost() + ":" + mailpit.getMappedPort(8025)
                + "/api/v1/messages?limit=500");
        HttpResponse<String> response = http.send(HttpRequest.newBuilder(uri).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        List<JsonNode> mails = new ArrayList<>();
        for (JsonNode mail : jsonMapper.readTree(response.body()).get("messages")) {
            for (JsonNode recipient : mail.get("To")) {
                if (to.equalsIgnoreCase(recipient.get("Address").asString())) {
                    mails.add(mail);
                }
            }
        }
        return mails;
    }
}
