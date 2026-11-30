package bioflix.notification.service;

import bioflix.notification.entity.Notification;
import bioflix.notification.entity.NotificationChannel;
import bioflix.notification.entity.NotificationStatus;
import bioflix.notification.entity.NotificationType;
import bioflix.notification.exception.DeliveryFailedException;
import bioflix.notification.messaging.EmailJobPublisher;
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
    private EmailJobPublisher emailJobs;

    @BeforeEach
    void setUp() {
        repository = mock(NotificationRepository.class);
        emailSender = mock(EmailSender.class);
        smsSender = mock(SmsSender.class);
        emailJobs = mock(EmailJobPublisher.class);
        meters = new SimpleMeterRegistry();
        service = service("direct");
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

    // ---- serverless mode (app.mail.delivery=queue)

    @Test
    void queueModeHandsTheEmailToTheFunction() {
        NotificationService queued = service("queue");
        Notification row = givenNoRowYet();

        queued.deliver(event, NotificationType.WELCOME, NotificationChannel.EMAIL, USER, "anna@example.com", MESSAGE);

        verify(emailJobs).publish(row.getId(), "anna@example.com", MESSAGE, "c-1");
        verifyNoInteractions(emailSender);
        assertThat(row.getStatus()).isEqualTo(NotificationStatus.DISPATCHED);
        assertThat(count("dispatched")).isEqualTo(1.0);
    }

    @Test
    void dispatchedEmailIsNotDispatchedAgainOnRedelivery() {
        NotificationService queued = service("queue");
        Notification dispatched = newRow();
        dispatched.markDispatched();
        when(repository.findByTriggerEventIdAndChannelAndTemplate(any(), any(), any())).thenReturn(Optional.of(dispatched));

        queued.deliver(event, NotificationType.WELCOME, NotificationChannel.EMAIL, USER, "anna@example.com", MESSAGE);

        verifyNoInteractions(emailJobs, emailSender);
        assertThat(count("duplicate")).isEqualTo(1.0);
    }

    @Test
    void jobThatCannotBePublishedIsRetried() {
        NotificationService queued = service("queue");
        Notification row = givenNoRowYet();
        org.mockito.Mockito.doThrow(new IllegalStateException("RabbitMQ down"))
                .when(emailJobs).publish(any(), anyString(), any(), any());

        assertThatThrownBy(() -> queued.deliver(event, NotificationType.WELCOME, NotificationChannel.EMAIL, USER,
                "anna@example.com", MESSAGE)).isInstanceOf(DeliveryFailedException.class);

        assertThat(row.getStatus()).isEqualTo(NotificationStatus.QUEUED);
        assertThat(row.getLastError()).isEqualTo("RabbitMQ down");
    }

    @Test
    void smsIsStillSentDirectlyInQueueMode() {
        NotificationService queued = service("queue");
        when(repository.findByTriggerEventIdAndChannelAndTemplate(any(), any(), any())).thenReturn(Optional.empty());

        queued.deliver(event, NotificationType.BOOKING_CONFIRMED, NotificationChannel.SMS, USER, "+4512345678",
                new RenderedMessage("s", "b", "Kort", List.of()));

        verify(smsSender).send("+4512345678", "Kort");
        verifyNoInteractions(emailJobs);
    }

    @Test
    void functionResultCompletesTheNotificationOnce() {
        Notification dispatched = newRow();
        dispatched.markDispatched();
        UUID id = UUID.randomUUID();
        when(repository.findById(id)).thenReturn(Optional.of(dispatched));

        service.applyFunctionResult(id, true, "<msg-1@mailpit>", null);
        service.applyFunctionResult(id, false, null, "late duplicate");

        assertThat(dispatched.getStatus()).isEqualTo(NotificationStatus.SENT);
        assertThat(dispatched.getProviderMessageId()).isEqualTo("<msg-1@mailpit>");
        assertThat(count("sent")).isEqualTo(1.0);
    }

    @Test
    void failedFunctionResultMarksTheNotificationFailed() {
        Notification dispatched = newRow();
        dispatched.markDispatched();
        UUID id = UUID.randomUUID();
        when(repository.findById(id)).thenReturn(Optional.of(dispatched));

        service.applyFunctionResult(id, false, null, "550 mailbox unavailable");

        assertThat(dispatched.getStatus()).isEqualTo(NotificationStatus.FAILED);
        assertThat(dispatched.getLastError()).isEqualTo("550 mailbox unavailable");
    }

    @Test
    void resultForUnknownNotificationIsIgnored() {
        when(repository.findById(any())).thenReturn(Optional.empty());

        service.applyFunctionResult(UUID.randomUUID(), true, "x", null);

        assertThat(count("sent")).isZero();
    }

    private NotificationService service(String delivery) {
        return new NotificationService(repository, emailSender, smsSender, mock(PlatformTransactionManager.class),
                meters, emailJobs, delivery);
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
