package bioflix.notification.messaging;

import bioflix.notification.service.RenderedMessage;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.util.UUID;

/** Puts one e-mail on the job queue for the serverless e-mail function (app.mail.delivery=queue). */
@Component
public class EmailJobPublisher {

    private static final long CONFIRM_TIMEOUT_MS = 5_000;

    private final RabbitTemplate rabbitTemplate;
    private final JsonMapper jsonMapper;
    private final String jobsQueue;

    public EmailJobPublisher(RabbitTemplate rabbitTemplate, JsonMapper jsonMapper,
                             @Value("${app.rabbitmq.email-jobs-queue}") String jobsQueue) {
        this.rabbitTemplate = rabbitTemplate;
        this.jsonMapper = jsonMapper;
        this.jobsQueue = jobsQueue;
    }

    public void publish(UUID jobId, String to, RenderedMessage message, String correlationId) {
        EmailJob job = new EmailJob(jobId, to, message.subject(), message.body(),
                message.attachments().stream()
                        .map(a -> new EmailJob.Attachment(a.filename(), a.contentType(), a.content()))
                        .toList(),
                correlationId);

        MessageProperties properties = new MessageProperties();
        properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        properties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        properties.setMessageId(jobId.toString());
        properties.setCorrelationId(correlationId);
        Message amqpMessage = new Message(jsonMapper.writeValueAsBytes(job), properties);

        // Default exchange, routing key = queue name. Wait for RabbitMQ to confirm, so a lost job is an error here.
        rabbitTemplate.invoke(operations -> {
            operations.send("", jobsQueue, amqpMessage);
            operations.waitForConfirmsOrDie(CONFIRM_TIMEOUT_MS);
            return null;
        });
    }
}
