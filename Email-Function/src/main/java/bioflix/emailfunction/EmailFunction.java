package bioflix.emailfunction;

import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.ConnectionFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.util.concurrent.TimeoutException;

/**
 * The serverless e-mail function. KEDA starts it as a Kubernetes Job when notification-service.email-jobs has
 * messages; it sends them, reports each result to notification-service.email-results and exits when the queue
 * is empty. With no e-mails waiting, no pods run at all (scale to zero).
 */
public final class EmailFunction {

    private static final Logger log = LoggerFactory.getLogger(EmailFunction.class);

    private EmailFunction() {
    }

    public static void main(String[] args) {
        try {
            QueueWorker.Summary summary = run(Config.fromEnv(System.getenv()));
            log.info("Done: {} sent, {} failed, {} rejected", summary.sent(), summary.failed(), summary.rejected());
            System.exit(0);
        } catch (Exception ex) {
            // Unacknowledged jobs go back to the queue and are picked up by the next run
            log.error("E-mail function stopped: {}", ex.getMessage(), ex);
            System.exit(1);
        }
    }

    public static QueueWorker.Summary run(Config config) throws IOException, InterruptedException, TimeoutException {
        JsonMapper jsonMapper = JsonMapper.builder().build();
        Mailer mailer = new SmtpMailer(config.mailHost(), config.mailPort(), config.mailUser(), config.mailPassword(),
                config.mailFrom());
        JobProcessor processor = new JobProcessor(jsonMapper, mailer, config.sendAttempts(), config.backoff(),
                duration -> Thread.sleep(duration.toMillis()));
        QueueWorker worker = new QueueWorker(processor, jsonMapper, config.jobsQueue(), config.resultsQueue(),
                config.maxJobs());

        ConnectionFactory factory = new ConnectionFactory();
        factory.setHost(config.rabbitHost());
        factory.setPort(config.rabbitPort());
        factory.setUsername(config.rabbitUser());
        factory.setPassword(config.rabbitPassword());
        factory.setConnectionTimeout(10_000);

        try (Connection connection = factory.newConnection("email-function");
             Channel channel = connection.createChannel()) {
            return worker.drain(channel);
        }
    }
}
