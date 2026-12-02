package bioflix.payment.outbox;

import bioflix.payment.service.PaymentService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.MDC;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitOperations;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Transactional outbox relay without a broker: order, publisher confirms, retry on failure, MDC. */
@ExtendWith(MockitoExtension.class)
class OutboxRelayTest {

    private static final String EXCHANGE = "cinema.events";

    @Mock OutboxEventRepository repository;
    @Mock RabbitTemplate rabbitTemplate;

    private OutboxRelay relay() {
        return new OutboxRelay(repository, rabbitTemplate, EXCHANGE, 50, Duration.ofDays(7));
    }

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void publishesWithRoutingKeyMessageIdAndWaitsForTheBrokerConfirm() throws Exception {
        OutboxEvent event = event("payment.completed");
        when(repository.lockNextUnpublished(50)).thenReturn(List.of(event));

        RabbitOperations ops = mock(RabbitOperations.class);
        AtomicReference<String> correlationWhileSending = new AtomicReference<>();
        when(rabbitTemplate.invoke(any())).thenAnswer(inv -> {
            correlationWhileSending.set(MDC.get(PaymentService.CORRELATION_ID));
            RabbitOperations.OperationsCallback<?> callback = inv.getArgument(0);
            return callback.doInRabbit(ops);
        });

        relay().publishPending();

        ArgumentCaptor<Message> sent = ArgumentCaptor.forClass(Message.class);
        verify(ops).send(eq(EXCHANGE), eq("payment.completed"), sent.capture());
        verify(ops).waitForConfirmsOrDie(5_000L);

        MessageProperties props = sent.getValue().getMessageProperties();
        assertThat(props.getMessageId()).isEqualTo(event.getId().toString());
        assertThat(props.getType()).isEqualTo("payment.completed");
        assertThat(props.getAppId()).isEqualTo("payment-service");
        assertThat(props.getContentType()).isEqualTo(MessageProperties.CONTENT_TYPE_JSON);
        assertThat(new String(sent.getValue().getBody(), StandardCharsets.UTF_8)).isEqualTo(event.getPayload());

        assertThat(event.getPublishedAt()).isNotNull();
        assertThat(event.getAttempts()).isEqualTo(1);
        assertThat(correlationWhileSending.get()).isEqualTo(event.getAggregateId().toString());
        assertThat(MDC.get(PaymentService.CORRELATION_ID)).isNull();
    }

    @Test
    void stopsAtTheFirstFailureToKeepTheOrder() {
        OutboxEvent first = event("payment.completed");
        OutboxEvent second = event("payment.failed");
        OutboxEvent third = event("payment.refunded");
        when(repository.lockNextUnpublished(50)).thenReturn(List.of(first, second, third));
        when(rabbitTemplate.invoke(any()))
                .thenReturn(null)
                .thenThrow(new AmqpException("broker down"));

        relay().publishPending();

        assertThat(first.getPublishedAt()).isNotNull();
        assertThat(second.getPublishedAt()).isNull();
        assertThat(second.getAttempts()).isEqualTo(1);
        assertThat(second.getLastError()).isEqualTo("broker down");
        assertThat(third.getAttempts()).isZero();                  // not tried – sent after #2 on the next poll
        verify(rabbitTemplate, times(2)).invoke(any());
        assertThat(MDC.get(PaymentService.CORRELATION_ID)).isNull();
    }

    @Test
    void nothingToPublishIsANoOp() {
        when(repository.lockNextUnpublished(50)).thenReturn(List.of());

        relay().publishPending();

        verify(rabbitTemplate, times(0)).invoke(any());
    }

    @Test
    void cleanupDeletesEventsPublishedMoreThanAWeekAgo() {
        when(repository.deletePublishedBefore(any())).thenReturn(3);

        relay().deleteOldPublished();

        ArgumentCaptor<Instant> before = ArgumentCaptor.forClass(Instant.class);
        verify(repository).deletePublishedBefore(before.capture());
        Instant weekAgo = Instant.now().minus(Duration.ofDays(7));
        assertThat(before.getValue()).isBetween(weekAgo.minusSeconds(60), weekAgo.plusSeconds(60));
    }

    private static OutboxEvent event(String type) {
        UUID bookingId = UUID.randomUUID();
        return new OutboxEvent(UUID.randomUUID(), bookingId, type,
                "{\"type\":\"" + type + "\",\"correlationId\":\"" + bookingId + "\"}", Instant.now());
    }
}
