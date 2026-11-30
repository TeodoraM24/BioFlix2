package bioflix.systemtest;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.ConnectionFactory;
import org.awaitility.core.ConditionTimeoutException;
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
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * System-level cooperation test: the real user-service and notification-service images (built from their
 * Dockerfiles) run together with their own Postgres databases, one shared RabbitMQ and Mailpit.
 * The test acts on user-service over HTTP and checks what notification-service does with the events.
 * Booking events are published to the broker directly, the way booking-service would send them.
 */
@Testcontainers
class UserNotificationCooperationTest {

    private static final Duration WAIT = Duration.ofSeconds(60);
    private static final Duration STARTUP = Duration.ofMinutes(5);
    private static final String NOTIFICATION_QUEUE = "notification-service.events";

    private static final Network NETWORK = Network.newNetwork();

    @Container
    static RabbitMQContainer rabbit = new RabbitMQContainer("rabbitmq:4-management-alpine")
            .withNetwork(NETWORK)
            .withNetworkAliases("rabbitmq");

    @Container
    static PostgreSQLContainer userDb = new PostgreSQLContainer("postgres:17-alpine")
            .withDatabaseName("users_db").withUsername("postgres").withPassword("postgres")
            .withNetwork(NETWORK).withNetworkAliases("user-db");

    @Container
    static PostgreSQLContainer notificationDb = new PostgreSQLContainer("postgres:17-alpine")
            .withDatabaseName("notifications_db").withUsername("postgres").withPassword("postgres")
            .withNetwork(NETWORK).withNetworkAliases("notification-db");

    @Container
    static GenericContainer<?> mailpit = new GenericContainer<>("axllent/mailpit:v1.27")
            .withNetwork(NETWORK).withNetworkAliases("mailpit")
            .withExposedPorts(8025)
            .waitingFor(Wait.forHttp("/api/v1/info").forPort(8025));

    @Container
    static GenericContainer<?> userService = new GenericContainer<>(image("user-service", "../User-Service-main"))
            .withNetwork(NETWORK)
            .withEnv("SPRING_PROFILES_ACTIVE", "dev")
            .withEnv("DB_HOST", "user-db")
            .withEnv("DB_PORT", "5432")
            .withEnv("RABBITMQ_HOST", "rabbitmq")
            .withEnv("ADMIN_EMAILS", "admin@system.test")
            .withExposedPorts(8081)
            .waitingFor(Wait.forHttp("/actuator/health").forPort(8081).withStartupTimeout(STARTUP))
            .dependsOn(rabbit, userDb);

    @Container
    static GenericContainer<?> notificationService = new GenericContainer<>(
            image("notification-service", "../Notification-Service-main"))
            .withNetwork(NETWORK)
            .withEnv("DB_HOST", "notification-db")
            .withEnv("DB_PORT", "5432")
            .withEnv("RABBITMQ_HOST", "rabbitmq")
            .withEnv("MAIL_HOST", "mailpit")
            .withEnv("MAIL_PORT", "1025")
            .withExposedPorts(8086)
            .waitingFor(Wait.forHttp("/actuator/health").forPort(8086).withStartupTimeout(STARTUP))
            .dependsOn(rabbit, notificationDb, mailpit);

    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static Connection amqp;

    @BeforeAll
    static void connect() throws Exception {
        ConnectionFactory factory = new ConnectionFactory();
        factory.setHost(rabbit.getHost());
        factory.setPort(rabbit.getAmqpPort());
        factory.setUsername("guest");
        factory.setPassword("guest");
        amqp = factory.newConnection("system-test");
    }

    @AfterAll
    static void disconnect() throws Exception {
        if (amqp != null) {
            amqp.close();
        }
    }

    // ---------------------------------------------------------------- tests

    @Test
    void registeringInUserServiceSendsAWelcomeEmailFromNotificationService() throws Exception {
        TestUser anna = register("Anna Hansen");

        JsonNode mail = awaitMail(anna.email(), "Velkommen til BioFlix");
        assertThat(mail).isNotNull();

        JsonNode log = JSON.readTree(get(notificationUrl("/api/v1/notifications/me"), "X-User-Id", anna.userId()).body());
        assertThat(log).hasSize(1);
        assertThat(log.get(0).get("template").asString()).isEqualTo("WELCOME");
        assertThat(log.get(0).get("status").asString()).isEqualTo("SENT");
        assertThat(log.get(0).get("recipient").asString()).isEqualTo(anna.email());
    }

    @Test
    void emailChangedInUserServiceIsUsedForLaterBookingEmails() throws Exception {
        TestUser anna = register("Anna");
        awaitMail(anna.email(), "Velkommen til BioFlix");
        String newEmail = "new-" + anna.email();

        long acked = notificationAcks();
        HttpResponse<String> update = send(HttpRequest.newBuilder(URI.create(userUrl("/api/v1/users/me")))
                .header("Authorization", "Bearer " + anna.token())
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString("""
                        {"email":"%s","fullName":"Anna Hansen"}
                        """.formatted(newEmail))));
        assertThat(update.statusCode()).isEqualTo(200);
        awaitNotificationHasHandled(acked + 1);

        publishBookingConfirmed(anna.userId());

        awaitMail(newEmail, "Din bestilling er bekræftet – Dune");
        assertThat(mailsTo(anna.email())).hasSize(1);
    }

    @Test
    void userDeletedInUserServiceGetsNoMoreEmails() throws Exception {
        TestUser anna = register("Anna");
        awaitMail(anna.email(), "Velkommen til BioFlix");

        long acked = notificationAcks();
        HttpResponse<String> deleted = send(HttpRequest.newBuilder(URI.create(userUrl("/api/v1/users/me")))
                .header("Authorization", "Bearer " + anna.token())
                .DELETE());
        assertThat(deleted.statusCode()).isEqualTo(204);
        awaitNotificationHasHandled(acked + 1);

        long beforeBooking = notificationAcks();
        publishBookingConfirmed(anna.userId());
        awaitNotificationHasHandled(beforeBooking + 1);

        assertThat(mailsTo(anna.email())).hasSize(1);
    }

    @Test
    void eventsWrittenWhileTheBrokerIsDownAreDeliveredWhenItIsBack() throws Exception {
        var docker = rabbit.getDockerClient();
        TestUser anna;
        docker.pauseContainerCmd(rabbit.getContainerId()).exec();
        try {
            anna = register("Anna");
            Thread.sleep(3000);
            assertThat(mailsTo(anna.email())).isEmpty();
        } finally {
            docker.unpauseContainerCmd(rabbit.getContainerId()).exec();
        }

        assertThat(awaitMail(anna.email(), "Velkommen til BioFlix")).isNotNull();
    }

    // ---------------------------------------------------------------- user-service

    private record TestUser(String userId, String email, String token) {
    }

    private TestUser register(String name) throws Exception {
        String sub = "auth0|" + UUID.randomUUID();
        String email = "u-" + UUID.randomUUID().toString().substring(0, 8) + "@system.test";
        HttpResponse<String> tokenResponse = send(HttpRequest.newBuilder(URI.create(userUrl("/api/v1/dev/token")))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("""
                        {"sub":"%s","email":"%s","name":"%s"}
                        """.formatted(sub, email, name))));
        assertThat(tokenResponse.statusCode()).isEqualTo(200);
        String token = JSON.readTree(tokenResponse.body()).get("access_token").asString();

        HttpResponse<String> me = get(userUrl("/api/v1/users/me"), "Authorization", "Bearer " + token);
        assertThat(me.statusCode()).isEqualTo(200);
        return new TestUser(JSON.readTree(me.body()).get("id").asString(), email, token);
    }

    private static String userUrl(String path) {
        return "http://" + userService.getHost() + ":" + userService.getMappedPort(8081) + path;
    }

    private static String notificationUrl(String path) {
        return "http://" + notificationService.getHost() + ":" + notificationService.getMappedPort(8086) + path;
    }

    // ---------------------------------------------------------------- RabbitMQ

    private void publishBookingConfirmed(String userId) throws Exception {
        String eventId = UUID.randomUUID().toString();
        String body = """
                {"eventId":"%s","type":"booking.confirmed","version":1,"occurredAt":"%s",
                 "producer":"booking-service","correlationId":"%s",
                 "data":{"bookingId":"b-1","userId":"%s","movieTitle":"Dune","hallName":"Sal 1",
                         "startsAt":"2026-12-01T19:00:00Z","seats":[{"row":"F","number":7,"price":15500}]}}
                """.formatted(eventId, Instant.now(), eventId, userId);
        try (Channel channel = amqp.createChannel()) {
            AMQP.BasicProperties properties = new AMQP.BasicProperties.Builder()
                    .contentType("application/json").messageId(eventId).deliveryMode(2).build();
            channel.basicPublish("cinema.events", "booking.confirmed", properties, body.getBytes(StandardCharsets.UTF_8));
        }
    }

    /** Messages notification-service has acknowledged on its queue so far (RabbitMQ management API). */
    private long notificationAcks() throws Exception {
        JsonNode stats = JSON.readTree(rabbitApi("/api/queues/%2F/" + NOTIFICATION_QUEUE)).get("message_stats");
        return stats == null || stats.get("ack") == null ? 0 : stats.get("ack").asLong();
    }

    private void awaitNotificationHasHandled(long acks) {
        untilTrue(() -> notificationAcks() >= acks, "notification-service to handle " + acks + " messages");
    }

    private String rabbitApi(String path) throws Exception {
        String auth = Base64.getEncoder().encodeToString("guest:guest".getBytes(StandardCharsets.UTF_8));
        return send(HttpRequest.newBuilder(URI.create(rabbit.getHttpUrl() + path))
                .header("Authorization", "Basic " + auth).GET()).body();
    }

    // ---------------------------------------------------------------- Mailpit

    private JsonNode awaitMail(String to, String subject) {
        JsonNode[] found = new JsonNode[1];
        untilTrue(() -> {
            for (JsonNode mail : mailsTo(to)) {
                if (subject.equals(mail.get("Subject").asString())) {
                    found[0] = mail;
                    return true;
                }
            }
            return false;
        }, "e-mail '" + subject + "' to " + to);
        return found[0];
    }

    private List<JsonNode> mailsTo(String to) throws Exception {
        String url = "http://" + mailpit.getHost() + ":" + mailpit.getMappedPort(8025) + "/api/v1/messages?limit=500";
        List<JsonNode> mails = new ArrayList<>();
        for (JsonNode mail : JSON.readTree(send(HttpRequest.newBuilder(URI.create(url)).GET()).body()).get("messages")) {
            for (JsonNode recipient : mail.get("To")) {
                if (to.equalsIgnoreCase(recipient.get("Address").asString())) {
                    mails.add(mail);
                }
            }
        }
        return mails;
    }

    // ---------------------------------------------------------------- plumbing

    private static HttpResponse<String> get(String url, String header, String value) throws Exception {
        return send(HttpRequest.newBuilder(URI.create(url)).header(header, value).GET());
    }

    private static HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
        return HTTP.send(request.timeout(Duration.ofSeconds(30)).build(), HttpResponse.BodyHandlers.ofString());
    }

    /** Waits for the condition; on timeout the service logs are printed so a CI failure can be understood. */
    private static void untilTrue(Callable<Boolean> condition, String what) {
        try {
            await(what).atMost(WAIT).pollInterval(Duration.ofMillis(500)).until(condition);
        } catch (ConditionTimeoutException ex) {
            System.out.println("===== user-service log =====\n" + userService.getLogs());
            System.out.println("===== notification-service log =====\n" + notificationService.getLogs());
            throw ex;
        }
    }

    /** Builds the service's own Dockerfile; the image is kept so Docker's layer cache speeds up the next run. */
    private static ImageFromDockerfile image(String name, String directory) {
        return new ImageFromDockerfile("bioflix-" + name + ":system-test", false)
                .withFileFromPath(".", Path.of(directory).toAbsolutePath().normalize());
    }
}
