package bioflix.emailfunction;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.ConnectionFactory;
import com.rabbitmq.client.GetResponse;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Runs the whole function against a real RabbitMQ and Mailpit, the way the KEDA job runs it. */
@Testcontainers
class EmailFunctionIntegrationTest {

    private static final String JOBS = "notification-service.email-jobs";
    private static final String RESULTS = "notification-service.email-results";
    private static final String DLX = "notification-service.dlx";

    @Container
    static RabbitMQContainer rabbit = new RabbitMQContainer("rabbitmq:4-management-alpine");

    @Container
    static GenericContainer<?> mailpit = new GenericContainer<>("axllent/mailpit:v1.27")
            .withExposedPorts(1025, 8025)
            .waitingFor(Wait.forHttp("/api/v1/info").forPort(8025));

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static Connection connection;
    private static Channel channel;

    @BeforeAll
    static void connect() throws Exception {
        ConnectionFactory factory = new ConnectionFactory();
        factory.setHost(rabbit.getHost());
        factory.setPort(rabbit.getAmqpPort());
        connection = factory.newConnection();
        channel = connection.createChannel();
        // Same topology notification-service declares
        channel.exchangeDeclare(DLX, "direct", true);
        for (String queue : List.of(JOBS, RESULTS)) {
            channel.queueDeclare(queue, true, false, false,
                    Map.of("x-dead-letter-exchange", DLX, "x-dead-letter-routing-key", queue + ".dlq"));
            channel.queueDeclare(queue + ".dlq", true, false, false, null);
            channel.queueBind(queue + ".dlq", DLX, queue + ".dlq");
        }
    }

    @AfterAll
    static void disconnect() throws Exception {
        connection.close();
    }

    @BeforeEach
    void emptyQueues() throws Exception {
        for (String queue : List.of(JOBS, RESULTS, JOBS + ".dlq")) {
            channel.queuePurge(queue);
        }
    }

    @Test
    void sendsEveryJobReportsTheResultsAndStopsWhenTheQueueIsEmpty() throws Exception {
        UUID welcome = UUID.randomUUID();
        UUID tickets = UUID.randomUUID();
        String to = "u-" + welcome.toString().substring(0, 8) + "@example.com";
        String png = Base64.getEncoder().encodeToString(pngBytes());
        publishJob("""
                {"jobId":"%s","to":"%s","subject":"Velkommen til BioFlix","body":"Hej Anna","correlationId":"c-1"}
                """.formatted(welcome, to));
        publishJob("""
                {"jobId":"%s","to":"%s","subject":"Dine billetter – Dune","body":"Her er dine billetter",
                 "attachments":[{"filename":"billet-T-1.png","contentType":"image/png","content":"%s"},
                                {"filename":"billet-T-2.png","contentType":"image/png","content":"%s"}]}
                """.formatted(tickets, to, png, png));
        publishJob("this is not a job");

        QueueWorker.Summary summary = EmailFunction.run(config(mailpit.getMappedPort(1025)));

        assertThat(summary).isEqualTo(new QueueWorker.Summary(2, 0, 1));
        assertThat(messageCount(JOBS)).isZero();

        List<JsonNode> mails = mailsTo(to);
        assertThat(mails).extracting(m -> m.get("Subject").asString())
                .containsExactlyInAnyOrder("Velkommen til BioFlix", "Dine billetter – Dune");
        assertThat(mails).filteredOn(m -> m.get("Subject").asString().startsWith("Dine"))
                .first().satisfies(m -> assertThat(m.get("Attachments").asInt()).isEqualTo(2));

        Map<String, JsonNode> results = takeResults();
        assertThat(results).containsOnlyKeys(welcome.toString(), tickets.toString());
        assertThat(results.get(welcome.toString()).get("status").asString()).isEqualTo("SENT");
        assertThat(results.get(welcome.toString()).get("providerMessageId").asString()).isNotBlank();

        assertThat(new String(channel.basicGet(JOBS + ".dlq", true).getBody(), StandardCharsets.UTF_8))
                .isEqualTo("this is not a job");
    }

    @Test
    void mailServerDownGivesAFailedResultInsteadOfLosingTheJob() throws Exception {
        UUID job = UUID.randomUUID();
        publishJob("""
                {"jobId":"%s","to":"x@example.com","subject":"Velkommen til BioFlix","body":"Hej"}
                """.formatted(job));

        QueueWorker.Summary summary = EmailFunction.run(config(1));   // nothing listens on port 1

        assertThat(summary).isEqualTo(new QueueWorker.Summary(0, 1, 0));
        JsonNode result = takeResults().get(job.toString());
        assertThat(result.get("status").asString()).isEqualTo("FAILED");
        assertThat(result.get("attempts").asInt()).isEqualTo(2);
        assertThat(result.get("error").asString()).isNotBlank();
    }

    @Test
    void emptyQueueMeansTheFunctionExitsAtOnce() throws Exception {
        assertThat(EmailFunction.run(config(mailpit.getMappedPort(1025)))).isEqualTo(new QueueWorker.Summary(0, 0, 0));
    }

    // ---------------------------------------------------------------- helpers

    private static Config config(int smtpPort) {
        Map<String, String> env = new HashMap<>();
        env.put("RABBITMQ_HOST", rabbit.getHost());
        env.put("RABBITMQ_PORT", String.valueOf(rabbit.getAmqpPort()));
        env.put("MAIL_HOST", mailpit.getHost());
        env.put("MAIL_PORT", String.valueOf(smtpPort));
        env.put("SEND_ATTEMPTS", "2");
        env.put("BACKOFF_MS", "50");
        return Config.fromEnv(env);
    }

    private static void publishJob(String body) throws Exception {
        channel.basicPublish("", JOBS, new AMQP.BasicProperties.Builder().contentType("application/json").build(),
                body.getBytes(StandardCharsets.UTF_8));
    }

    private static long messageCount(String queue) throws Exception {
        return channel.messageCount(queue);
    }

    private static Map<String, JsonNode> takeResults() throws Exception {
        Map<String, JsonNode> results = new HashMap<>();
        GetResponse response;
        while ((response = channel.basicGet(RESULTS, true)) != null) {
            JsonNode result = JSON.readTree(response.getBody());
            results.put(result.get("jobId").asString(), result);
        }
        return results;
    }

    private static List<JsonNode> mailsTo(String to) throws Exception {
        URI uri = URI.create("http://" + mailpit.getHost() + ":" + mailpit.getMappedPort(8025) + "/api/v1/messages");
        HttpResponse<String> response = HTTP.send(HttpRequest.newBuilder(uri).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        List<JsonNode> mails = new ArrayList<>();
        for (JsonNode mail : JSON.readTree(response.body()).get("messages")) {
            for (JsonNode recipient : mail.get("To")) {
                if (to.equalsIgnoreCase(recipient.get("Address").asString())) {
                    mails.add(mail);
                }
            }
        }
        return mails;
    }

    private static byte[] pngBytes() {
        return new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
    }
}
