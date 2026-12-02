package bioflix.payment.messaging;

import bioflix.payment.inbox.ProcessedEvent;
import bioflix.payment.inbox.ProcessedEventRepository;
import bioflix.payment.service.PaymentService;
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
 * The booking.* consumer without RabbitMQ or a database: parsing, idempotency (inbox) and dead-lettering of
 * invalid messages. The flow through a real broker is covered by PaymentFlowIntegrationTest.
 */
@ExtendWith(MockitoExtension.class)
class BookingEventListenerTest {

    private static final Instant NOW = Instant.parse("2030-01-01T18:00:00Z");

    @Mock PaymentService paymentService;
    @Mock ProcessedEventRepository processedEvents;

    private final UUID eventId = UUID.randomUUID();
    private final UUID bookingId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();

    private BookingEventListener listener() {
        return new BookingEventListener(paymentService, processedEvents, JsonMapper.builder().build(),
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void bookingCreatedMakesAPaymentAndIsRemembered() {
        listener().onMessage(message(envelope(EventTypes.BOOKING_CREATED,
                "{\"bookingId\":\"" + bookingId + "\",\"userId\":\"" + userId + "\",\"showtimeId\":\"s1\","
                        + "\"amount\":31000,\"currency\":\"DKK\",\"expiresAt\":\"2030-01-01T18:15:00Z\","
                        + "\"seats\":[{\"row\":\"F\",\"number\":7}]}")));

        verify(paymentService).handleBookingCreated(bookingId, userId, 31000, "DKK",
                Instant.parse("2030-01-01T18:15:00Z"));
        ArgumentCaptor<ProcessedEvent> saved = ArgumentCaptor.forClass(ProcessedEvent.class);
        verify(processedEvents).save(saved.capture());
        assertThat(saved.getValue().getEventId()).isEqualTo(eventId);
        assertThat(saved.getValue().getEventType()).isEqualTo(EventTypes.BOOKING_CREATED);
        assertThat(saved.getValue().getProcessedAt()).isEqualTo(NOW);
    }

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void correlationIdIsInTheLogsWhileHandlingAndRemovedAfterwards() {
        AtomicReference<String> duringHandling = new AtomicReference<>();
        doAnswer(inv -> {
            duringHandling.set(MDC.get(PaymentService.CORRELATION_ID));
            return null;
        }).when(paymentService).handleBookingCancelled(bookingId, false, "USER");

        listener().onMessage(message(envelope(EventTypes.BOOKING_CANCELLED,
                "{\"bookingId\":\"" + bookingId + "\",\"reason\":\"USER\"}")));

        assertThat(duringHandling.get()).isEqualTo(bookingId.toString());   // envelope correlationId = bookingId
        assertThat(MDC.get(PaymentService.CORRELATION_ID)).isNull();
    }

    @Test
    void bookingCancelledPassesWasPaidOnAndTreatsMissingAsFalse() {
        listener().onMessage(message(envelope(EventTypes.BOOKING_CANCELLED,
                "{\"bookingId\":\"" + bookingId + "\",\"reason\":\"USER\",\"wasPaid\":true}")));
        verify(paymentService).handleBookingCancelled(bookingId, true, "USER");

        UUID other = UUID.randomUUID();
        listener().onMessage(message(envelope(EventTypes.BOOKING_CANCELLED,
                "{\"bookingId\":\"" + other + "\",\"reason\":\"EXPIRED\"}")));
        verify(paymentService).handleBookingCancelled(other, false, "EXPIRED");
    }

    @Test
    void redeliveredEventIsSkipped() {
        when(processedEvents.existsById(eventId)).thenReturn(true);

        listener().onMessage(message(envelope(EventTypes.BOOKING_CANCELLED,
                "{\"bookingId\":\"" + bookingId + "\",\"reason\":\"USER\"}")));

        verifyNoInteractions(paymentService);
        verify(processedEvents, never()).save(any());
    }

    @Test
    void otherEventTypesAreIgnoredButRemembered() {
        listener().onMessage(message(envelope("booking.confirmed", "{\"bookingId\":\"" + bookingId + "\"}")));

        verifyNoInteractions(paymentService);
        verify(processedEvents).save(any(ProcessedEvent.class));
    }

    @Test
    void bookingCreatedWithoutAValidAmountOrCurrencyIsDeadLettered() {
        String ids = "\"bookingId\":\"" + bookingId + "\",\"userId\":\"" + userId + "\"";

        assertRejected(message(envelope(EventTypes.BOOKING_CREATED, "{" + ids + ",\"currency\":\"DKK\"}")));
        assertRejected(message(envelope(EventTypes.BOOKING_CREATED, "{" + ids + ",\"amount\":-1,\"currency\":\"DKK\"}")));
        assertRejected(message(envelope(EventTypes.BOOKING_CREATED, "{" + ids + ",\"amount\":100}")));
        assertRejected(message(envelope(EventTypes.BOOKING_CREATED, "{" + ids + ",\"amount\":\"lots\"}"))); // not a number

        verifyNoInteractions(paymentService);
        verify(processedEvents, never()).save(any());
    }

    @Test
    void invalidIdsAreDeadLettered() {
        assertRejected(message(envelope(EventTypes.BOOKING_CREATED,
                "{\"bookingId\":\"nope\",\"userId\":\"" + userId + "\",\"amount\":100,\"currency\":\"DKK\"}")));
        assertRejected(message(envelope(EventTypes.BOOKING_CREATED,
                "{\"bookingId\":\"" + bookingId + "\",\"amount\":100,\"currency\":\"DKK\"}")));     // no userId
        assertRejected(message(envelope(EventTypes.BOOKING_CANCELLED, "{\"reason\":\"USER\"}")));     // no bookingId

        verifyNoInteractions(paymentService);
    }

    @Test
    void unreadableMessagesAreDeadLettered() {
        assertRejected(message("not json at all"));
        assertRejected(message("{\"type\":\"booking.created\",\"data\":{}}"));                         // no eventId
        assertRejected(message("{\"eventId\":\"" + eventId + "\",\"data\":{}}"));                       // no type
        assertRejected(message("{\"eventId\":\"" + eventId + "\",\"type\":\"booking.created\",\"data\":\"x\"}"));

        verifyNoInteractions(paymentService, processedEvents);
    }

    // ------------------------------------------------------------------ helpers

    private void assertRejected(Message message) {
        assertThatThrownBy(() -> listener().onMessage(message))
                .isInstanceOf(AmqpRejectAndDontRequeueException.class);
    }

    private String envelope(String type, String dataJson) {
        return "{\"eventId\":\"" + eventId + "\",\"type\":\"" + type + "\",\"version\":1,"
                + "\"occurredAt\":\"2030-01-01T17:59:00Z\",\"producer\":\"booking-service\","
                + "\"correlationId\":\"" + bookingId + "\",\"data\":" + dataJson + "}";
    }

    private static Message message(String body) {
        return MessageBuilder.withBody(body.getBytes(StandardCharsets.UTF_8)).build();
    }
}
