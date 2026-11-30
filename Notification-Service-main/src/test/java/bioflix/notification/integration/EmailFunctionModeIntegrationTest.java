package bioflix.notification.integration;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * app.mail.delivery=queue: e-mails are not sent by this service but handed to the serverless e-mail function as
 * jobs, and the function's results update the notification log. The function itself is played by the test.
 */
@SpringBootTest
@Testcontainers
@TestPropertySource(properties = {
        "app.mail.delivery=queue",
        "spring.rabbitmq.listener.simple.retry.initial-interval=200ms",
        "spring.rabbitmq.listener.simple.retry.max-retries=1"
})
class EmailFunctionModeIntegrationTest {

    private static final String JOBS = "notification-service.email-jobs";
    private static final String RESULTS = "notification-service.email-results";
    private static final Duration WAIT = Duration.ofSeconds(20);

    @Container @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    @Container @ServiceConnection
    static RabbitMQContainer rabbit = new RabbitMQContainer("rabbitmq:4-management-alpine");

    @Autowired RabbitTemplate rabbitTemplate;
    @Autowired JdbcTemplate jdbc;
    @Autowired JsonMapper jsonMapper;

    @Test
    void welcomeEmailBecomesAJobAndTheResultMarksItSent() {
        UUID user = UUID.randomUUID();
        String email = "u-" + user.toString().substring(0, 8) + "@example.com";

        publish("user.registered", """
                {"userId":"%s","email":"%s","fullName":"Anna Hansen"}
                """.formatted(user, email));

        JsonNode job = awaitJobFor(email);
        String notificationId = job.get("jobId").asString();
        assertThat(job.get("subject").asString()).isEqualTo("Velkommen til BioFlix");
        assertThat(job.get("body").asString()).contains("Hej Anna Hansen");
        assertThat(job.get("correlationId").asString()).startsWith("corr-");
        assertThat(status(notificationId)).isEqualTo("DISPATCHED");

        sendResult("""
                {"jobId":"%s","status":"SENT","providerMessageId":"<abc@mailpit>","attempts":1}
                """.formatted(notificationId));

        await().atMost(WAIT).until(() -> "SENT".equals(status(notificationId)));
        assertThat(jdbc.queryForObject("SELECT provider_message_id FROM notifications WHERE id = ?::uuid",
                String.class, notificationId)).isEqualTo("<abc@mailpit>");
    }

    @Test
    void failedResultMarksTheNotificationFailed() {
        UUID user = UUID.randomUUID();
        String email = "u-" + user.toString().substring(0, 8) + "@example.com";
        publish("user.registered", """
                {"userId":"%s","email":"%s","fullName":"Bob"}
                """.formatted(user, email));
        String notificationId = awaitJobFor(email).get("jobId").asString();

        sendResult("""
                {"jobId":"%s","status":"FAILED","error":"550 mailbox unavailable","attempts":3}
                """.formatted(notificationId));

        await().atMost(WAIT).until(() -> "FAILED".equals(status(notificationId)));
    }

    @Test
    void ticketJobCarriesTheQrCodesAsBase64() {
        UUID user = UUID.randomUUID();
        String email = "u-" + user.toString().substring(0, 8) + "@example.com";
        publish("user.registered", """
                {"userId":"%s","email":"%s","fullName":"Anna"}
                """.formatted(user, email));
        awaitJobFor(email);

        publish("ticket.issued", """
                {"bookingId":"b-1","userId":"%s","movieTitle":"Dune","tickets":[
                  {"ticketNumber":"T-1","row":"F","number":7,"qrToken":"signed-1"},
                  {"ticketNumber":"T-2","row":"F","number":8,"qrToken":"signed-2"}]}
                """.formatted(user));

        JsonNode job = awaitJobFor(email);
        assertThat(job.get("subject").asString()).isEqualTo("Dine billetter – Dune");
        assertThat(job.get("attachments")).hasSize(2);
        byte[] png = Base64.getDecoder().decode(job.get("attachments").get(0).get("content").asString());
        assertThat(png).startsWith((byte) 0x89, (byte) 'P', (byte) 'N', (byte) 'G');
    }

    @Test
    void unreadableResultGoesToItsDeadLetterQueue() {
        rabbitTemplate.send("", RESULTS, json("not json at all"));

        await().atMost(WAIT).until(() -> {
            Message dead = rabbitTemplate.receive(RESULTS + ".dlq", 500);
            return dead != null && new String(dead.getBody(), StandardCharsets.UTF_8).contains("not json");
        });
    }

    // ---------------------------------------------------------------- helpers

    private void publish(String type, String data) {
        UUID eventId = UUID.randomUUID();
        String envelope = """
                {"eventId":"%s","type":"%s","version":1,"occurredAt":"%s","producer":"test",
                 "correlationId":"corr-%s","data":%s}
                """.formatted(eventId, type, Instant.now(), eventId, data);
        rabbitTemplate.send("cinema.events", type, json(envelope));
    }

    private void sendResult(String body) {
        rabbitTemplate.send("", RESULTS, json(body));
    }

    private static Message json(String body) {
        MessageProperties properties = new MessageProperties();
        properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        return new Message(body.getBytes(StandardCharsets.UTF_8), properties);
    }

    /** Plays the e-mail function: takes jobs off the queue until one for this address shows up. */
    private JsonNode awaitJobFor(String email) {
        JsonNode[] found = new JsonNode[1];
        await().atMost(WAIT).until(() -> {
            Message message = rabbitTemplate.receive(JOBS, 500);
            if (message == null) {
                return false;
            }
            JsonNode job = jsonMapper.readTree(message.getBody());
            if (email.equals(job.get("to").asString())) {
                found[0] = job;
                return true;
            }
            return false;
        });
        return found[0];
    }

    private String status(String notificationId) {
        List<String> rows = jdbc.queryForList("SELECT status FROM notifications WHERE id = ?::uuid", String.class,
                notificationId);
        return rows.isEmpty() ? null : rows.get(0);
    }
}
