package bioflix.notification.messaging;

import bioflix.notification.service.NotificationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** Results from the serverless e-mail function: updates the notification from DISPATCHED to SENT / FAILED. */
@Component
public class EmailResultListener {

    private static final Logger log = LoggerFactory.getLogger(EmailResultListener.class);

    private final JsonMapper jsonMapper;
    private final NotificationService notificationService;

    public EmailResultListener(JsonMapper jsonMapper, NotificationService notificationService) {
        this.jsonMapper = jsonMapper;
        this.notificationService = notificationService;
    }

    @RabbitListener(queues = "${app.rabbitmq.email-results-queue}")
    public void onResult(Message message) {
        EmailResult result;
        try {
            result = jsonMapper.readValue(message.getBody(), EmailResult.class);
        } catch (JacksonException ex) {
            throw new AmqpRejectAndDontRequeueException("Invalid e-mail result: " + ex.getOriginalMessage(), ex);
        }
        if (result.jobId() == null || result.status() == null) {
            log.error("Rejecting e-mail result without jobId/status");
            throw new AmqpRejectAndDontRequeueException("E-mail result without jobId or status");
        }
        notificationService.applyFunctionResult(result.jobId(), result.sent(), result.providerMessageId(),
                result.error());
    }
}
