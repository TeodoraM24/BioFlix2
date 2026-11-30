package bioflix.notification.config;

import bioflix.notification.messaging.EventRoutingKeys;
import bioflix.notification.messaging.InvalidEventException;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.boot.amqp.autoconfigure.RabbitListenerRetrySettingsCustomizer;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarable;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.ArrayList;
import java.util.List;

@Configuration
public class RabbitConfig {

    @Value("${app.rabbitmq.exchange}")
    private String exchangeName;

    @Value("${app.rabbitmq.queue}")
    private String queueName;

    @Value("${app.rabbitmq.dead-letter-exchange}")
    private String deadLetterExchangeName;

    @Value("${app.rabbitmq.dead-letter-queue}")
    private String deadLetterQueueName;

    @Bean
    public Declarables notificationTopology() {
        TopicExchange exchange = new TopicExchange(exchangeName, true, false);
        DirectExchange deadLetterExchange = new DirectExchange(deadLetterExchangeName, true, false);

        Queue queue = QueueBuilder.durable(queueName)
                .deadLetterExchange(deadLetterExchangeName)
                .deadLetterRoutingKey(deadLetterQueueName)
                .build();
        Queue deadLetterQueue = QueueBuilder.durable(deadLetterQueueName).build();

        List<Declarable> declarables = new ArrayList<>(List.of(
                exchange, deadLetterExchange, queue, deadLetterQueue,
                BindingBuilder.bind(deadLetterQueue).to(deadLetterExchange).with(deadLetterQueueName)));

        for (String routingKey : EventRoutingKeys.SUBSCRIBED) {
            Binding binding = BindingBuilder.bind(queue).to(exchange).with(routingKey);
            declarables.add(binding);
        }
        return new Declarables(declarables);
    }

    /**
     * Queues to and from the serverless e-mail function. Declared in both delivery modes, so they exist before
     * the first job (KEDA watches the length of the jobs queue). A job or result that cannot be read is
     * dead-lettered to its own .dlq queue.
     */
    @Bean
    public Declarables emailFunctionTopology(@Value("${app.rabbitmq.email-jobs-queue}") String jobsQueue,
                                             @Value("${app.rabbitmq.email-results-queue}") String resultsQueue) {
        DirectExchange deadLetterExchange = new DirectExchange(deadLetterExchangeName, true, false);
        List<Declarable> declarables = new ArrayList<>();
        for (String name : List.of(jobsQueue, resultsQueue)) {
            Queue dlq = QueueBuilder.durable(name + ".dlq").build();
            declarables.add(QueueBuilder.durable(name)
                    .deadLetterExchange(deadLetterExchangeName)
                    .deadLetterRoutingKey(name + ".dlq")
                    .build());
            declarables.add(dlq);
            declarables.add(BindingBuilder.bind(dlq).to(deadLetterExchange).with(name + ".dlq"));
        }
        return new Declarables(declarables);
    }

    @Bean
    public RabbitListenerRetrySettingsCustomizer skipRetryForInvalidMessages() {
        return settings -> settings.setExceptionPredicate(RabbitConfig::isRetryable);
    }

    static boolean isRetryable(Throwable ex) {
        for (Throwable t = ex; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof InvalidEventException || t instanceof AmqpRejectAndDontRequeueException) {
                return false;
            }
        }
        return true;
    }
}
