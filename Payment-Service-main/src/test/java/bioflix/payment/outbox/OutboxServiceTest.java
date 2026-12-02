package bioflix.payment.outbox;

import bioflix.payment.entity.Payment;
import bioflix.payment.messaging.EventTypes;
import bioflix.payment.messaging.PaymentEvents.PaymentCompleted;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;

/** The outbox row holds the full event envelope exactly as the event contract describes it. */
@ExtendWith(MockitoExtension.class)
class OutboxServiceTest {

    @Mock OutboxEventRepository repository;

    private final JsonMapper jsonMapper = JsonMapper.builder().build();

    @Test
    void enqueueStoresTheEnvelopeWithBookingIdAsCorrelationId() {
        Payment payment = new Payment(UUID.randomUUID(), UUID.randomUUID(), 13500, "DKK", Instant.now());
        payment.markPaid("pi_1", "BF-20300101-ABCDEF12", "https://pay.stripe.com/receipts/1", Instant.now());

        new OutboxService(repository, jsonMapper)
                .enqueue(EventTypes.PAYMENT_COMPLETED, payment.getBookingId(), PaymentCompleted.from(payment));

        ArgumentCaptor<OutboxEvent> saved = ArgumentCaptor.forClass(OutboxEvent.class);
        verify(repository).save(saved.capture());
        OutboxEvent row = saved.getValue();
        assertThat(row.getEventType()).isEqualTo(EventTypes.PAYMENT_COMPLETED);
        assertThat(row.getAggregateId()).isEqualTo(payment.getBookingId());
        assertThat(row.getPublishedAt()).isNull();

        JsonNode envelope = jsonMapper.readTree(row.getPayload());
        assertThat(envelope.get("eventId").asString()).isEqualTo(row.getId().toString());
        assertThat(envelope.get("type").asString()).isEqualTo("payment.completed");
        assertThat(envelope.get("version").asInt()).isEqualTo(1);
        assertThat(envelope.get("producer").asString()).isEqualTo("payment-service");
        assertThat(envelope.get("correlationId").asString()).isEqualTo(payment.getBookingId().toString());
        assertThat(envelope.get("occurredAt").isNull()).isFalse();

        JsonNode data = envelope.get("data");
        assertThat(data.get("paymentId").asString()).isEqualTo(payment.getId().toString());
        assertThat(data.get("amount").asInt()).isEqualTo(13500);
        assertThat(data.get("currency").asString()).isEqualTo("DKK");
        assertThat(data.get("receiptNumber").asString()).isEqualTo("BF-20300101-ABCDEF12");
    }
}
