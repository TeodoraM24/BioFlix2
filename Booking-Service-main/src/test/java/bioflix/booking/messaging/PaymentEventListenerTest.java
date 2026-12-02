package bioflix.booking.messaging;

import bioflix.booking.inbox.ProcessedEvent;
import bioflix.booking.inbox.ProcessedEventRepository;
import bioflix.booking.service.BookingService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.MDC;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The payment.* consumer without RabbitMQ or a database: parsing, idempotency (inbox) and dead-lettering of
 * invalid messages. The happy path through a real broker is covered by BookingFlowIntegrationTest.
 */
@ExtendWith(MockitoExtension.class)
class PaymentEventListenerTest {

    private static final Instant NOW = Instant.parse("2030-01-01T18:00:00Z");

    @Mock BookingService bookingService;
    @Mock ProcessedEventRepository processedEvents;

    private final UUID eventId = UUID.randomUUID();
    private final UUID bookingId = UUID.randomUUID();
    private final UUID paymentId = UUID.randomUUID();

    private PaymentEventListener listener() {
        return new PaymentEventListener(bookingService, processedEvents, JsonMapper.builder().build(),
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void paymentCompletedConfirmsTheBookingAndIsRemembered() {
        AtomicReference<String> correlationDuringHandling = new AtomicReference<>();
        doAnswer(inv -> {
            correlationDuringHandling.set(MDC.get(BookingService.CORRELATION_ID));
            return null;
        }).when(bookingService).handlePaymentCompleted(bookingId, paymentId);

        listener().onMessage(message(envelope(EventTypes.PAYMENT_COMPLETED,
                "{\"paymentId\":\"" + paymentId + "\",\"bookingId\":\"" + bookingId + "\",\"amount\":13500,"
                        + "\"currency\":\"DKK\",\"receiptNumber\":\"BF-1\",\"extraField\":true}")));

        verify(bookingService).handlePaymentCompleted(bookingId, paymentId);
        ArgumentCaptor<ProcessedEvent> saved = ArgumentCaptor.forClass(ProcessedEvent.class);
        verify(processedEvents).save(saved.capture());
        assertThat(saved.getValue().getEventId()).isEqualTo(eventId);
        assertThat(saved.getValue().getEventType()).isEqualTo(EventTypes.PAYMENT_COMPLETED);
        assertThat(saved.getValue().getProcessedAt()).isEqualTo(NOW);

        // correlationId (= bookingId) is in every log line while handling, and gone afterwards
        assertThat(correlationDuringHandling.get()).isEqualTo(bookingId.toString());
        assertThat(MDC.get(BookingService.CORRELATION_ID)).isNull();
    }

    @Test
    void paymentFailedCancelsTheBooking() {
        listener().onMessage(message(envelope(EventTypes.PAYMENT_FAILED,
                "{\"paymentId\":\"" + paymentId + "\",\"bookingId\":\"" + bookingId + "\",\"reason\":\"Card declined\"}")));

        verify(bookingService).handlePaymentFailed(bookingId, "Card declined");
        verify(processedEvents).save(any(ProcessedEvent.class));
    }

    @Test
    void redeliveredEventIsSkipped() {
        when(processedEvents.existsById(eventId)).thenReturn(true);

        listener().onMessage(message(envelope(EventTypes.PAYMENT_COMPLETED,
                "{\"paymentId\":\"" + paymentId + "\",\"bookingId\":\"" + bookingId + "\"}")));

        verifyNoInteractions(bookingService);
        verify(processedEvents, never()).save(any());
    }

    @Test
    void unknownEventTypeIsIgnoredButRemembered() {
        listener().onMessage(message(envelope("payment.something-new", "{\"foo\":1}")));

        verifyNoInteractions(bookingService);
        verify(processedEvents).save(any(ProcessedEvent.class));
    }

    @Test
    void unreadableJsonGoesStraightToTheDeadLetterQueue() {
        assertRejected(message("this is not json"));
        assertRejected(message("{\"type\":\"payment.completed\",\"data\":{}}"));                       // no eventId
        assertRejected(message("{\"eventId\":\"" + eventId + "\",\"type\":\"payment.completed\",\"data\":[1,2]}"));
        assertRejected(message("{\"eventId\":\"" + eventId + "\",\"type\":\"payment.completed\"}"));    // no data

        verifyNoInteractions(bookingService, processedEvents);
    }

    @Test
    void invalidIdsAreRejectedAndNotRemembered() {
        assertRejected(message(envelope(EventTypes.PAYMENT_COMPLETED,
                "{\"paymentId\":\"" + paymentId + "\",\"bookingId\":\"not-a-uuid\"}")));
        assertRejected(message(envelope(EventTypes.PAYMENT_COMPLETED,
                "{\"bookingId\":\"" + bookingId + "\"}")));                                             // no paymentId
        assertRejected(message(envelope(EventTypes.PAYMENT_FAILED, "{\"reason\":\"x\"}")));                // no bookingId

        verifyNoInteractions(bookingService);
        verify(processedEvents, never()).save(any());
        assertThat(MDC.get(BookingService.CORRELATION_ID)).isNull();
    }

    // ------------------------------------------------------------------ helpers

    private void assertRejected(Message message) {
        assertThatThrownBy(() -> listener().onMessage(message))
                .isInstanceOf(AmqpRejectAndDontRequeueException.class);
    }

    private String envelope(String type, String dataJson) {
        return "{\"eventId\":\"" + eventId + "\",\"type\":\"" + type + "\",\"version\":1,"
                + "\"occurredAt\":\"2030-01-01T17:59:00Z\",\"producer\":\"payment-service\","
                + "\"correlationId\":\"" + bookingId + "\",\"data\":" + dataJson + "}";
    }

    private static Message message(String body) {
        return MessageBuilder.withBody(body.getBytes(StandardCharsets.UTF_8)).build();
    }
}
