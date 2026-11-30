package bioflix.emailfunction;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.GetResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.util.concurrent.TimeoutException;

/**
 * Takes jobs off the queue one at a time until it is empty (or maxJobs is reached), then returns – the function
 * exits and KEDA starts a new job when more e-mails arrive.
 *
 * A job is only acknowledged after its result has been confirmed by RabbitMQ. If the function dies in between,
 * the job is delivered again (at-least-once): the e-mail may be sent twice, but never lost.
 */
public class QueueWorker {

    private static final Logger log = LoggerFactory.getLogger(QueueWorker.class);
    private static final long CONFIRM_TIMEOUT_MS = 5_000;

    public record Summary(int sent, int failed, int rejected) {
        public int handled() {
            return sent + failed + rejected;
        }
    }

    private final JobProcessor processor;
    private final JsonMapper jsonMapper;
    private final String jobsQueue;
    private final String resultsQueue;
    private final int maxJobs;

    public QueueWorker(JobProcessor processor, JsonMapper jsonMapper, String jobsQueue, String resultsQueue, int maxJobs) {
        this.processor = processor;
        this.jsonMapper = jsonMapper;
        this.jobsQueue = jobsQueue;
        this.resultsQueue = resultsQueue;
        this.maxJobs = maxJobs;
    }

    public Summary drain(Channel channel) throws IOException, InterruptedException, TimeoutException {
        channel.confirmSelect();
        int sent = 0;
        int failed = 0;
        int rejected = 0;

        while (sent + failed + rejected < maxJobs) {
            GetResponse response = channel.basicGet(jobsQueue, false);
            if (response == null) {
                break;
            }
            long tag = response.getEnvelope().getDeliveryTag();

            EmailJob job;
            try {
                job = processor.parse(response.getBody());
            } catch (InvalidJobException ex) {
                log.error("Rejecting job – goes to {}.dlq: {}", jobsQueue, ex.getMessage());
                channel.basicReject(tag, false);
                rejected++;
                continue;
            }

            EmailResult result = processor.process(job);
            publishResult(channel, result, job.correlationId());
            channel.basicAck(tag, false);
            if ("SENT".equals(result.status())) {
                sent++;
            } else {
                failed++;
            }
        }
        return new Summary(sent, failed, rejected);
    }

    private void publishResult(Channel channel, EmailResult result, String correlationId)
            throws IOException, InterruptedException, TimeoutException {
        AMQP.BasicProperties properties = new AMQP.BasicProperties.Builder()
                .contentType("application/json")
                .deliveryMode(2)
                .messageId(result.jobId().toString())
                .correlationId(correlationId)
                .appId("email-function")
                .build();
        channel.basicPublish("", resultsQueue, properties, jsonMapper.writeValueAsBytes(result));
        channel.waitForConfirmsOrDie(CONFIRM_TIMEOUT_MS);
    }
}
