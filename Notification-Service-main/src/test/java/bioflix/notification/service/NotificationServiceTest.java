package bioflix.notification.service;

import bioflix.notification.entity.Notification;
import bioflix.notification.entity.NotificationChannel;
import bioflix.notification.entity.NotificationStatus;
import bioflix.notification.entity.NotificationType;
import bioflix.notification.exception.DeliveryFailedException;
import bioflix.notification.messaging.EventEnvelope;
import bioflix.notification.repository.NotificationRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Idempotent delivery: a redelivered event never sends the same e-mail twice. */
class NotificationServiceTest {

    private static final UUID USER = UUID.randomUUID();
    private static final RenderedMessage MESSAGE = RenderedMessage.email("Velkommen", "Hej Anna");

    private NotificationRepository repository;
    private EmailSender emailSender;
    private SmsSender smsSender;
    private NotificationService service;
    private EventEnvelope event;
    private SimpleMeterRegistry meters;

    @BeforeEach
    void setUp() {
        repository = mock(NotificationRepository.class);
        emailSender = mock(EmailSender.class);
        smsSender = mock(SmsSender.class);
        meters = new SimpleMeterRegistry();
        service = new NotificationService(repository, emailSender, smsSender, mock(PlatformTransactionManager.class),
                meters);
        event = new EventEnvelope(UUID.randomUUID(), "user.registered", 1, Instant.now(), "user-service", "c-1", null);
        when(repository.saveAndFlush(any(Notification.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void firstDeliverySendsAndMarksSent() {
        Notification row = givenNoRowYet();
        when(emailSender.send(eq("anna@example.com"), eq("Velkommen"), eq("Hej Anna"), anyList())).thenReturn("msg-1");

        service.deliver(event, NotificationType.WELCOME, NotificationChannel.EMAIL, USER, "anna@example.com", MESSAGE);

        assertThat(row.getStatus()).isEqualTo(NotificationStatus.SENT);
        assertThat(row.getAttempts()).isEqualTo((short) 1);
        verify(repository).save(row);
        assertThat(count("sent")).isEqualTo(1.0);
    }

    @Test
    void duplicatesAndFailuresAreCountedSeparately() {
        Notification sent = newRow();
        sent.markSent("msg-1");
        when(repository.findByTriggerEventIdAndChannelAndTemplate(any(), any(), any())).thenReturn(Optional.of(sent));
        service.deliver(event, NotificationType.WELCOME, NotificationChannel.EMAIL, USER, "anna@example.com", MESSAGE);

        givenNoRowYet();
        when(emailSender.send(anyString(), anyString(), anyString(), anyList()))
                .thenThrow(new IllegalStateException("SMTP down"));
        assertThatThrownBy(() -> service.deliver(event, NotificationType.WELCOME, NotificationChannel.EMAIL, USER,
                "anna@example.com", MESSAGE)).isInstanceOf(DeliveryFailedException.class);

        assertThat(count("duplicate")).isEqualTo(1.0);
        assertThat(count("failed")).isEqualTo(1.0);
        assertThat(count("sent")).isZero();
    }

    private double count(String outcome) {
        var counter = meters.find("bioflix.notifications").tag("outcome", outcome).counter();
        return counter == null ? 0 : counter.count();
    }

    @Test
    void alreadySentIsNotSentAgain() {
        Notification sent = newRow();
        sent.markSent("msg-1");
        when(repository.findByTriggerEventIdAndChannelAndTemplate(event.eventId(), NotificationChannel.EMAIL,
                NotificationType.WELCOME)).thenReturn(Optional.of(sent));

        service.deliver(event, NotificationType.WELCOME, NotificationChannel.EMAIL, USER, "anna@example.com", MESSAGE);

        verifyNoInteractions(emailSender);
    }

    @Test
    void failedSendIsLoggedAndThrownSoTheMessageIsRetried() {
        Notification row = givenNoRowYet();
        when(emailSender.send(anyString(), anyString(), anyString(), anyList()))
                .thenThrow(new IllegalStateException("SMTP down"));

        assertThatThrownBy(() -> service.deliver(event, NotificationType.WELCOME, NotificationChannel.EMAIL, USER,
                "anna@example.com", MESSAGE))
                .isInstanceOf(DeliveryFailedException.class);

        assertThat(row.getStatus()).isEqualTo(NotificationStatus.QUEUED);
        assertThat(row.getAttempts()).isEqualTo((short) 1);
        assertThat(row.getLastError()).isEqualTo("SMTP down");
        verify(repository).save(row);
    }

    @Test
    void failedNotificationIsRetriedWhenTheEventIsRedriven() {
        Notification failed = newRow();
        failed.markFailed("gave up");
        when(repository.findByTriggerEventIdAndChannelAndTemplate(any(), any(), any())).thenReturn(Optional.of(failed));

        service.deliver(event, NotificationType.WELCOME, NotificationChannel.EMAIL, USER, "anna@example.com", MESSAGE);

        assertThat(failed.getStatus()).isEqualTo(NotificationStatus.SENT);
    }

    @Test
    void smsGoesThroughTheSmsSender() {
        when(repository.findByTriggerEventIdAndChannelAndTemplate(any(), any(), any())).thenReturn(Optional.empty());
        RenderedMessage withSms = new RenderedMessage("s", "b", "Kort tekst", List.of());

        service.deliver(event, NotificationType.BOOKING_CONFIRMED, NotificationChannel.SMS, USER, "+4512345678", withSms);

        verify(smsSender).send("+4512345678", "Kort tekst");
        verifyNoInteractions(emailSender);
    }

    @Test
    void markFailedOnlyTouchesQueuedRows() {
        Notification queued = newRow();
        when(repository.findByTriggerEventIdAndStatus(event.eventId(), NotificationStatus.QUEUED))
                .thenReturn(List.of(queued));

        service.markFailed(event.eventId(), "retries used up");

        assertThat(queued.getStatus()).isEqualTo(NotificationStatus.FAILED);
        assertThat(queued.getLastError()).isEqualTo("retries used up");
    }

    private Notification givenNoRowYet() {
        Notification row = newRow();
        when(repository.findByTriggerEventIdAndChannelAndTemplate(any(), any(), any())).thenReturn(Optional.empty());
        when(repository.saveAndFlush(any(Notification.class))).thenReturn(row);
        return row;
    }

    private Notification newRow() {
        return new Notification(event.eventId(), event.type(), "c-1", NotificationType.WELCOME,
                NotificationChannel.EMAIL, USER, "anna@example.com", "Velkommen", "Hej Anna");
    }
}
