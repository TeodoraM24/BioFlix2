package bioflix.payment.stripe;

import bioflix.payment.entity.Payment;
import bioflix.payment.service.PaymentService;
import bioflix.payment.stripe.StripeGateway.WebhookEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.MDC;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Which Stripe webhook leads to which payment change – and that each Stripe event is handled only once. */
@ExtendWith(MockitoExtension.class)
class StripeWebhookServiceTest {

    private static final Instant NOW = Instant.parse("2030-01-01T18:00:00Z");

    @Mock StripeGateway stripe;
    @Mock PaymentService paymentService;
    @Mock StripeWebhookEventRepository handledEvents;

    private StripeWebhookService service;
    private Payment payment;

    @BeforeEach
    void setUp() {
        service = new StripeWebhookService(stripe, paymentService, handledEvents, Clock.fixed(NOW, ZoneOffset.UTC));
        payment = new Payment(UUID.randomUUID(), UUID.randomUUID(), 13500, "DKK", NOW.plusSeconds(900));
        payment.attachCheckout("cs_current", "https://checkout.stripe.com/c/pay/cs_current", NOW.plusSeconds(1800));
    }

    @Test
    void paidCheckoutCompletesThePaymentAndTheEventIsRemembered() {
        stripeSends(checkout("evt_1", "checkout.session.completed", "cs_current", "paid", "pi_1"));

        service.handle("payload", "sig");

        verify(paymentService).handlePaid(payment.getId(), "pi_1");
        ArgumentCaptor<StripeWebhookEvent> saved = ArgumentCaptor.forClass(StripeWebhookEvent.class);
        verify(handledEvents).save(saved.capture());
        assertThat(saved.getValue().getEventId()).isEqualTo("evt_1");
        assertThat(saved.getValue().getEventType()).isEqualTo("checkout.session.completed");
        assertThat(saved.getValue().getReceivedAt()).isEqualTo(NOW);
    }

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void bookingIdIsTheCorrelationIdWhileHandlingTheWebhook() {
        stripeSends(checkout("evt_1", "checkout.session.completed", "cs_current", "paid", "pi_1"));
        AtomicReference<String> duringHandling = new AtomicReference<>();
        doAnswer(inv -> {
            duringHandling.set(MDC.get(PaymentService.CORRELATION_ID));
            return null;
        }).when(paymentService).handlePaid(payment.getId(), "pi_1");

        service.handle("payload", "sig");

        assertThat(duringHandling.get()).isEqualTo(payment.getBookingId().toString());
        assertThat(MDC.get(PaymentService.CORRELATION_ID)).isNull();
    }

    @Test
    void freeCheckoutAlsoCountsAsPaid() {
        stripeSends(checkout("evt_1", "checkout.session.completed", "cs_current", "no_payment_required", null));

        service.handle("payload", "sig");

        verify(paymentService).handlePaid(payment.getId(), null);
    }

    @Test
    void completedButNotYetPaidWaitsForTheAsyncResult() {
        stripeSends(checkout("evt_1", "checkout.session.completed", "cs_current", "unpaid", null));

        service.handle("payload", "sig");

        verify(paymentService, never()).handlePaid(any(), any());
        verify(paymentService, never()).handleFailed(any(), anyString());
    }

    @Test
    void asyncPaymentSucceededOrFailed() {
        stripeSends(checkout("evt_ok", "checkout.session.async_payment_succeeded", "cs_current", "paid", "pi_2"));
        service.handle("payload", "sig");
        verify(paymentService).handlePaid(payment.getId(), "pi_2");

        stripeSends(checkout("evt_ko", "checkout.session.async_payment_failed", "cs_current", "unpaid", null));
        service.handle("payload", "sig");
        verify(paymentService).handleFailed(payment.getId(), "Payment failed");
    }

    @Test
    void onlyTheCurrentCheckoutExpiringFailsThePayment() {
        stripeSends(checkout("evt_old", "checkout.session.expired", "cs_old", null, null));
        service.handle("payload", "sig");
        verify(paymentService, never()).handleFailed(any(), anyString());

        stripeSends(checkout("evt_cur", "checkout.session.expired", "cs_current", null, null));
        service.handle("payload", "sig");
        verify(paymentService).handleFailed(payment.getId(), "Checkout expired");
    }

    @Test
    void retriedStripeEventIsSkipped() {
        when(stripe.parseWebhook("payload", "sig"))
                .thenReturn(checkout("evt_1", "checkout.session.completed", "cs_current", "paid", "pi_1"));
        when(handledEvents.existsById("evt_1")).thenReturn(true);

        service.handle("payload", "sig");

        verify(handledEvents, never()).save(any());
        verifyNoInteractions(paymentService);
    }

    @Test
    void eventsThatAreNotAboutACheckoutAreIgnoredButRemembered() {
        when(stripe.parseWebhook("payload", "sig"))
                .thenReturn(new WebhookEvent("evt_pi", "payment_intent.created", null, null, null, null));

        service.handle("payload", "sig");

        verify(handledEvents).save(any(StripeWebhookEvent.class));
        verifyNoInteractions(paymentService);
    }

    @Test
    void unknownCheckoutSessionIsIgnored() {
        WebhookEvent event = new WebhookEvent("evt_x", "checkout.session.completed", "cs_unknown", "paid", "pi_x", null);
        when(stripe.parseWebhook("payload", "sig")).thenReturn(event);
        when(paymentService.findForStripeSession("cs_unknown", null)).thenReturn(Optional.empty());

        service.handle("payload", "sig");

        verify(paymentService, never()).handlePaid(any(), any());
    }

    @Test
    void otherCheckoutEventTypesAreOnlyLogged() {
        stripeSends(checkout("evt_1", "checkout.session.something_new", "cs_current", "paid", "pi_1"));

        service.handle("payload", "sig");

        verify(paymentService, never()).handlePaid(any(), any());
        verify(paymentService, never()).handleFailed(any(), anyString());
    }

    @Test
    void badSignatureIsRejectedBeforeAnythingIsSaved() {
        when(stripe.parseWebhook("payload", "forged"))
                .thenThrow(new StripeGateway.InvalidSignatureException("Invalid Stripe signature"));

        assertThatThrownBy(() -> service.handle("payload", "forged"))
                .isInstanceOf(StripeGateway.InvalidSignatureException.class);
        verifyNoInteractions(handledEvents, paymentService);
    }

    // ------------------------------------------------------------------ helpers

    private WebhookEvent checkout(String eventId, String type, String sessionId, String paymentStatus,
                                  String paymentIntentId) {
        return new WebhookEvent(eventId, type, sessionId, paymentStatus, paymentIntentId,
                payment.getBookingId().toString());
    }

    private void stripeSends(WebhookEvent event) {
        when(stripe.parseWebhook("payload", "sig")).thenReturn(event);
        when(paymentService.findForStripeSession(event.sessionId(), event.bookingId())).thenReturn(Optional.of(payment));
    }
}
