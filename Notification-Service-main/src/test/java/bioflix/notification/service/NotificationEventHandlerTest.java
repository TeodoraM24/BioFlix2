package bioflix.notification.service;

import bioflix.notification.entity.NotificationChannel;
import bioflix.notification.entity.NotificationType;
import bioflix.notification.entity.Recipient;
import bioflix.notification.exception.RecipientUnknownException;
import bioflix.notification.messaging.EventEnvelope;
import bioflix.notification.messaging.EventParser;
import bioflix.notification.messaging.InvalidEventException;
import bioflix.notification.repository.ProcessedEventRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class NotificationEventHandlerTest {

    private static final UUID USER = UUID.fromString("a91e44f0-1111-4c55-9a43-5d1b7f0e9a21");
    private static final Instant NOW = Instant.parse("2026-11-01T10:00:00Z");

    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private RecipientService recipients;
    private NotificationService notifications;
    private ProcessedEventRepository processedEvents;

    @BeforeEach
    void setUp() {
        recipients = mock(RecipientService.class);
        notifications = mock(NotificationService.class);
        processedEvents = mock(ProcessedEventRepository.class);
        when(processedEvents.claim(any(), anyString())).thenReturn(1);
        when(recipients.find(any())).thenReturn(Optional.empty());
    }

    // ---- inbox

    @Test
    void alreadyProcessedEventIsSkipped() {
        when(processedEvents.claim(any(), anyString())).thenReturn(0);

        handler(false).handle(event("booking.confirmed", bookingData(null)));

        verifyNoInteractions(notifications, recipients);
    }

    // ---- user.*

    @Test
    void userRegisteredStoresRecipientAndSendsWelcome() {
        when(recipients.find(USER)).thenReturn(Optional.of(recipient("anna@example.com", null, false)));

        handler(false).handle(event("user.registered", """
                {"userId":"%s","email":"anna@example.com","fullName":"Anna Hansen"}
                """.formatted(USER)));

        verify(recipients).upsert(USER, "anna@example.com", "Anna Hansen", null, false, NOW);
        ArgumentCaptor<RenderedMessage> message = ArgumentCaptor.forClass(RenderedMessage.class);
        verify(notifications).deliver(any(), eq(NotificationType.WELCOME), eq(NotificationChannel.EMAIL), eq(USER),
                eq("anna@example.com"), message.capture());
        assertThat(message.getValue().body()).contains("Hej Anna Hansen");
    }

    @Test
    void noWelcomeForAUserThatIsAlreadyDeleted() {
        Recipient deleted = new Recipient(USER);
        deleted.markDeleted(NOW.plusSeconds(60));
        when(recipients.find(USER)).thenReturn(Optional.of(deleted));

        handler(false).handle(event("user.registered", """
                {"userId":"%s","email":"anna@example.com","fullName":"Anna"}
                """.formatted(USER)));

        verifyNoInteractions(notifications);
    }

    @Test
    void userDeletedLeavesATombstone() {
        handler(false).handle(event("user.deleted", "{\"userId\":\"%s\"}".formatted(USER)));

        verify(recipients).markDeleted(USER, NOW);
        verifyNoInteractions(notifications);
    }

    @Test
    void userEventWithoutUserIdIsInvalid() {
        assertThatThrownBy(() -> handler(false).handle(event("user.updated", "{\"email\":\"a@b.dk\"}")))
                .isInstanceOf(InvalidEventException.class);
    }

    // ---- booking / payment / ticket

    @Test
    void bookingConfirmedIsSentToTheStoredEmail() {
        when(recipients.find(USER)).thenReturn(Optional.of(recipient("anna@example.com", null, false)));

        handler(false).handle(event("booking.confirmed", bookingData(null)));

        ArgumentCaptor<RenderedMessage> message = ArgumentCaptor.forClass(RenderedMessage.class);
        verify(notifications).deliver(any(), eq(NotificationType.BOOKING_CONFIRMED), eq(NotificationChannel.EMAIL),
                eq(USER), eq("anna@example.com"), message.capture());
        assertThat(message.getValue().subject()).contains("Dune");
        assertThat(message.getValue().body()).contains("Række F sæde 7").contains("310,00 DKK");
    }

    @Test
    void emailInTheEventIsUsedWhenWeDoNotKnowTheUserYet() {
        handler(false).handle(event("booking.confirmed", bookingData("from-event@example.com")));

        verify(notifications).deliver(any(), eq(NotificationType.BOOKING_CONFIRMED), eq(NotificationChannel.EMAIL),
                eq(USER), eq("from-event@example.com"), any());
    }

    @Test
    void unknownUserWithoutEmailIsRetriedLater() {
        assertThatThrownBy(() -> handler(false).handle(event("booking.confirmed", bookingData(null))))
                .isInstanceOf(RecipientUnknownException.class);
        verifyNoInteractions(notifications);
    }

    @Test
    void deletedUserGetsNoEmail() {
        Recipient deleted = new Recipient(USER);
        deleted.markDeleted(NOW);
        when(recipients.find(USER)).thenReturn(Optional.of(deleted));

        handler(false).handle(event("booking.confirmed", bookingData("from-event@example.com")));

        verifyNoInteractions(notifications);
    }

    @Test
    void customerEventWithoutUserIdIsInvalid() {
        assertThatThrownBy(() -> handler(false).handle(event("payment.completed", "{\"bookingId\":\"b-1\"}")))
                .isInstanceOf(InvalidEventException.class);
    }

    @Test
    void smsIsSentToo_whenEnabledAndTheUserOptedIn() {
        when(recipients.find(USER)).thenReturn(Optional.of(recipient("anna@example.com", "+45 12345678", true)));

        handler(true).handle(event("booking.confirmed", bookingData(null)));

        verify(notifications).deliver(any(), eq(NotificationType.BOOKING_CONFIRMED), eq(NotificationChannel.SMS),
                eq(USER), eq("+45 12345678"), any());
        verify(notifications, times(2)).deliver(any(), any(), any(), any(), anyString(), any());
    }

    @Test
    void noSmsWhenSmsIsDisabled() {
        when(recipients.find(USER)).thenReturn(Optional.of(recipient("anna@example.com", "+45 12345678", true)));

        handler(false).handle(event("booking.confirmed", bookingData(null)));

        verify(notifications, never()).deliver(any(), any(), eq(NotificationChannel.SMS), any(), anyString(), any());
    }

    @Test
    void ticketIssuedAttachesOneQrCodePerTicket() {
        when(recipients.find(USER)).thenReturn(Optional.of(recipient("anna@example.com", null, false)));

        handler(false).handle(event("ticket.issued", """
                {"bookingId":"b-1","userId":"%s","movieTitle":"Dune","tickets":[
                  {"ticketNumber":"T-1","row":"F","number":7,"qrToken":"token-1"},
                  {"ticketNumber":"T-2","row":"F","number":8,"qrToken":"token-2"},
                  {"ticketNumber":"T-3","row":"F","number":9}]}
                """.formatted(USER)));

        ArgumentCaptor<RenderedMessage> message = ArgumentCaptor.forClass(RenderedMessage.class);
        verify(notifications).deliver(any(), eq(NotificationType.TICKET_ISSUED), eq(NotificationChannel.EMAIL),
                eq(USER), eq("anna@example.com"), message.capture());
        assertThat(message.getValue().attachments()).hasSize(2);
        assertThat(message.getValue().attachments().get(0).contentType()).isEqualTo("image/png");
        assertThat(message.getValue().body()).contains("T-1").contains("T-3");
    }

    @Test
    void eventTypesWeDoNotHandleAreIgnored() {
        handler(false).handle(event("booking.created", "{}"));

        verifyNoInteractions(notifications);
        verify(recipients, never()).upsert(any(), any(), any(), any(), anyBoolean(), any());
    }

    // ---- helpers

    private NotificationEventHandler handler(boolean smsEnabled) {
        EventParser parser = new EventParser(jsonMapper);
        return new NotificationEventHandler(parser, recipients, notifications,
                new NotificationTemplates(new QrCodeGenerator()), processedEvents, smsEnabled);
    }

    private EventEnvelope event(String type, String data) {
        return new EventEnvelope(UUID.randomUUID(), type, 1, NOW, "test", "corr-1", jsonMapper.readTree(data));
    }

    private static String bookingData(String userEmail) {
        return """
                {"bookingId":"b-1","userId":"%s","movieTitle":"Dune","hallName":"Sal 1",
                 "startsAt":"2026-12-01T19:00:00Z","userEmail":%s,
                 "seats":[{"row":"F","number":7,"price":15500},{"row":"F","number":8,"price":15500}]}
                """.formatted(USER, userEmail == null ? "null" : "\"" + userEmail + "\"");
    }

    private static Recipient recipient(String email, String phone, boolean smsOptIn) {
        Recipient recipient = new Recipient(USER);
        recipient.update(email, "Anna Hansen", phone, smsOptIn, NOW);
        return recipient;
    }
}
