package bioflix.payment.service;

import bioflix.payment.dto.PaymentResponse;
import bioflix.payment.entity.Payment;
import bioflix.payment.entity.PaymentStatus;
import bioflix.payment.entity.Refund;
import bioflix.payment.exception.NotFoundException;
import bioflix.payment.exception.PaymentProviderException;
import bioflix.payment.messaging.EventTypes;
import bioflix.payment.messaging.PaymentEvents.PaymentCompleted;
import bioflix.payment.messaging.PaymentEvents.PaymentFailed;
import bioflix.payment.messaging.PaymentEvents.PaymentRefunded;
import bioflix.payment.outbox.OutboxService;
import bioflix.payment.repository.PaymentRepository;
import bioflix.payment.repository.RefundRepository;
import bioflix.payment.stripe.StripeGateway;
import bioflix.payment.stripe.StripeGateway.CheckoutSession;
import com.stripe.exception.ApiConnectionException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Limit;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit tests of the payment rules with mocked repositories, Stripe and outbox (no database, no Stripe, no
 * RabbitMQ). Covers the branches the integration test doesn't reach: Stripe errors, duplicates, admin access,
 * late payments and the dev endpoints.
 */
@ExtendWith(MockitoExtension.class)
class PaymentServiceTest {

    private static final Instant NOW = Instant.parse("2030-01-01T18:00:00Z");
    private static final UUID ALICE = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID BOB = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final String CHECKOUT_URL = "https://checkout.stripe.com/c/pay/cs_test_1";

    @Mock PaymentRepository payments;
    @Mock RefundRepository refunds;
    @Mock StripeGateway stripe;
    @Mock OutboxService outbox;

    private PaymentService service;

    @BeforeEach
    void setUp() {
        service = new PaymentService(payments, refunds, stripe, outbox, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    // ================================================================ booking.created

    @Test
    void bookingCreatedMakesAPendingPaymentWithUpperCaseCurrency() {
        UUID bookingId = UUID.randomUUID();
        when(payments.findByBookingId(bookingId)).thenReturn(Optional.empty());

        service.handleBookingCreated(bookingId, ALICE, 13500, "dkk", NOW.plusSeconds(900));

        ArgumentCaptor<Payment> saved = ArgumentCaptor.forClass(Payment.class);
        verify(payments).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(saved.getValue().getCurrency()).isEqualTo("DKK");
        assertThat(saved.getValue().getAmount()).isEqualTo(13500);
        assertThat(saved.getValue().getUserId()).isEqualTo(ALICE);
        verifyNoInteractions(stripe, outbox);
    }

    @Test
    void duplicateBookingCreatedIsIgnored() {
        Payment existing = pending(ALICE);
        when(payments.findByBookingId(existing.getBookingId())).thenReturn(Optional.of(existing));

        service.handleBookingCreated(existing.getBookingId(), ALICE, 13500, "DKK", NOW.plusSeconds(900));

        verify(payments, never()).saveAndFlush(any());
    }

    // ================================================================ booking.cancelled

    @Test
    void bookingCancelledBeforePaymentCancelsAndClosesTheCheckout() throws Exception {
        Payment p = withCheckout(pending(ALICE));
        when(payments.findByBookingId(p.getBookingId())).thenReturn(Optional.of(p));
        when(stripe.expireCheckoutSession("cs_test_1")).thenReturn(true);

        service.handleBookingCancelled(p.getBookingId(), false, "USER");

        assertThat(p.getStatus()).isEqualTo(PaymentStatus.CANCELLED);
        assertThat(p.getCheckoutUrl()).isNull();
        verify(payments).flush();
        verify(stripe, never()).refund(any());
        verifyNoInteractions(outbox);
    }

    @Test
    void closingTheCheckoutMayFailWithoutStoppingTheCancel() throws Exception {
        Payment stripeDown = withCheckout(pending(ALICE));
        when(payments.findByBookingId(stripeDown.getBookingId())).thenReturn(Optional.of(stripeDown));
        when(stripe.expireCheckoutSession("cs_test_1")).thenThrow(new ApiConnectionException("Stripe down"));

        service.handleBookingCancelled(stripeDown.getBookingId(), true, "EXPIRED");
        assertThat(stripeDown.getStatus()).isEqualTo(PaymentStatus.CANCELLED);

        Payment alreadyPaid = pending(ALICE);
        when(payments.findByBookingId(alreadyPaid.getBookingId())).thenReturn(Optional.of(alreadyPaid));
        when(stripe.expireCheckoutSession(null)).thenReturn(false);

        service.handleBookingCancelled(alreadyPaid.getBookingId(), false, "USER");
        assertThat(alreadyPaid.getStatus()).isEqualTo(PaymentStatus.CANCELLED);
    }

    @Test
    void paidBookingThatIsCancelledIsRefunded() throws Exception {
        Payment p = completed(ALICE, "pi_1");
        when(payments.findByBookingId(p.getBookingId())).thenReturn(Optional.of(p));
        when(refunds.findByPaymentId(p.getId())).thenReturn(Optional.empty());
        when(stripe.refund(p)).thenReturn("re_1");
        when(refunds.save(any(Refund.class))).thenAnswer(inv -> inv.getArgument(0));

        service.handleBookingCancelled(p.getBookingId(), true, "USER");

        assertThat(p.getStatus()).isEqualTo(PaymentStatus.REFUNDED);
        ArgumentCaptor<Refund> refund = ArgumentCaptor.forClass(Refund.class);
        verify(refunds).save(refund.capture());
        assertThat(refund.getValue().getReason()).isEqualTo("BOOKING_CANCELLED");
        assertThat(refund.getValue().getStripeRefundId()).isEqualTo("re_1");

        ArgumentCaptor<Object> data = ArgumentCaptor.forClass(Object.class);
        verify(outbox).enqueue(eq(EventTypes.PAYMENT_REFUNDED), eq(p.getBookingId()), data.capture());
        PaymentRefunded event = (PaymentRefunded) data.getValue();
        assertThat(event.refundId()).isEqualTo(refund.getValue().getId());
        assertThat(event.amount()).isEqualTo(13500);
    }

    @Test
    void aPaymentIsNeverRefundedTwice() throws Exception {
        Payment p = completed(ALICE, "pi_1");
        when(payments.findByBookingId(p.getBookingId())).thenReturn(Optional.of(p));
        when(refunds.findByPaymentId(p.getId()))
                .thenReturn(Optional.of(new Refund(p, "re_1", Refund.Reason.BOOKING_CANCELLED, NOW)));

        service.handleBookingCancelled(p.getBookingId(), true, "USER");

        assertThat(p.getStatus()).isEqualTo(PaymentStatus.REFUNDED);
        verify(stripe, never()).refund(any());
        verifyNoInteractions(outbox);
    }

    @Test
    void failedStripeRefundRollsBackSoTheMessageIsRetried() throws Exception {
        Payment p = completed(ALICE, "pi_1");
        when(payments.findByBookingId(p.getBookingId())).thenReturn(Optional.of(p));
        when(refunds.findByPaymentId(p.getId())).thenReturn(Optional.empty());
        when(stripe.refund(p)).thenThrow(new ApiConnectionException("Stripe down"));

        assertThatThrownBy(() -> service.handleBookingCancelled(p.getBookingId(), true, "USER"))
                .isInstanceOf(PaymentProviderException.class)
                .hasMessageContaining("Refund failed");
        verify(refunds, never()).save(any());
        verifyNoInteractions(outbox);
    }

    @Test
    void cancelForAnUnknownOrFinishedPaymentDoesNothing() {
        UUID unknown = UUID.randomUUID();
        when(payments.findByBookingId(unknown)).thenReturn(Optional.empty());
        service.handleBookingCancelled(unknown, false, "USER");
        verify(payments, never()).flush();

        Payment failed = pending(ALICE);
        failed.markFailed("Checkout expired");
        when(payments.findByBookingId(failed.getBookingId())).thenReturn(Optional.of(failed));
        service.handleBookingCancelled(failed.getBookingId(), false, "PAYMENT_FAILED");

        assertThat(failed.getStatus()).isEqualTo(PaymentStatus.FAILED);
        verifyNoInteractions(stripe, outbox, refunds);
    }

    // ================================================================ checkout

    @Test
    void checkoutLinkIsCreatedOnceForTheOwner() throws Exception {
        Payment p = pending(ALICE);
        when(payments.findByBookingId(p.getBookingId())).thenReturn(Optional.of(p));
        when(stripe.createCheckoutSession(eq(p), anyString(), eq(NOW)))
                .thenReturn(new CheckoutSession("cs_test_1", CHECKOUT_URL, NOW.plusSeconds(1800)));

        PaymentResponse first = service.getOrCreateCheckout(p.getBookingId(), ALICE, false);
        PaymentResponse second = service.getOrCreateCheckout(p.getBookingId(), ALICE, false);

        assertThat(first.checkoutUrl()).isEqualTo(CHECKOUT_URL);
        assertThat(second.checkoutUrl()).isEqualTo(CHECKOUT_URL);
        ArgumentCaptor<String> description = ArgumentCaptor.forClass(String.class);
        verify(stripe, times(1)).createCheckoutSession(eq(p), description.capture(), eq(NOW));
        assertThat(description.getValue()).isEqualTo("BioFlix booking "
                + p.getBookingId().toString().substring(0, 8).toUpperCase(Locale.ROOT));
    }

    @Test
    void anotherUsersPaymentLooksMissingButAnAdminCanSeeIt() {
        Payment p = withCheckout(pending(ALICE));
        lenient().when(payments.findByBookingId(p.getBookingId())).thenReturn(Optional.of(p));
        UUID unknown = UUID.randomUUID();
        lenient().when(payments.findByBookingId(unknown)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getOrCreateCheckout(p.getBookingId(), BOB, false))
                .isInstanceOf(NotFoundException.class);
        assertThat(service.getOrCreateCheckout(p.getBookingId(), BOB, true).userId()).isEqualTo(ALICE);
        assertThatThrownBy(() -> service.getOrCreateCheckout(unknown, ALICE, false))
                .isInstanceOf(NotFoundException.class);
        verifyNoInteractions(stripe);   // the open link was reused
    }

    @Test
    void noNewLinkWhenTheSeatHoldHasAlreadyRunOut() {
        Payment p = new Payment(UUID.randomUUID(), ALICE, 13500, "DKK", NOW.minusSeconds(1));
        when(payments.findByBookingId(p.getBookingId())).thenReturn(Optional.of(p));

        PaymentResponse response = service.getOrCreateCheckout(p.getBookingId(), ALICE, false);

        assertThat(response.status()).isEqualTo(PaymentStatus.PENDING);
        assertThat(response.checkoutUrl()).isNull();
        verifyNoInteractions(stripe);
    }

    @Test
    void stripeDownWhenCreatingTheLinkGivesAFriendlyError() throws Exception {
        Payment p = pending(ALICE);
        when(payments.findByBookingId(p.getBookingId())).thenReturn(Optional.of(p));
        when(stripe.createCheckoutSession(eq(p), anyString(), eq(NOW))).thenThrow(new ApiConnectionException("timeout"));

        assertThatThrownBy(() -> service.getOrCreateCheckout(p.getBookingId(), ALICE, false))
                .isInstanceOf(PaymentProviderException.class)
                .hasMessageContaining("try again");
        assertThat(p.getStripeSessionId()).isNull();
    }

    // ================================================================ Stripe results

    @Test
    void paidCompletesTheBookingAndPublishesPaymentCompleted() {
        Payment p = withCheckout(pending(ALICE));
        when(payments.findById(p.getId())).thenReturn(Optional.of(p));
        when(stripe.receiptUrl("pi_1")).thenReturn("https://pay.stripe.com/receipts/1");

        service.handlePaid(p.getId(), "pi_1");

        assertThat(p.getStatus()).isEqualTo(PaymentStatus.COMPLETED);
        assertThat(p.getReceiptNumber())
                .isEqualTo("BF-20300101-" + p.getId().toString().substring(0, 8).toUpperCase(Locale.ROOT));
        assertThat(p.getCompletedAt()).isEqualTo(NOW);

        ArgumentCaptor<Object> data = ArgumentCaptor.forClass(Object.class);
        verify(outbox).enqueue(eq(EventTypes.PAYMENT_COMPLETED), eq(p.getBookingId()), data.capture());
        PaymentCompleted event = (PaymentCompleted) data.getValue();
        assertThat(event.paymentId()).isEqualTo(p.getId());
        assertThat(event.receiptUrl()).isEqualTo("https://pay.stripe.com/receipts/1");
        verify(payments).flush();
    }

    @Test
    void moneyThatArrivesAfterTheBookingWasCancelledIsRefundedAtOnce() throws Exception {
        Payment p = withCheckout(pending(ALICE));
        p.markCancelled();
        when(payments.findById(p.getId())).thenReturn(Optional.of(p));
        when(refunds.findByPaymentId(p.getId())).thenReturn(Optional.empty());
        when(stripe.refund(p)).thenReturn("re_late");
        when(refunds.save(any(Refund.class))).thenAnswer(inv -> inv.getArgument(0));

        service.handlePaid(p.getId(), "pi_late");

        assertThat(p.getStatus()).isEqualTo(PaymentStatus.REFUNDED);
        assertThat(p.getStripePaymentIntent()).isEqualTo("pi_late");
        ArgumentCaptor<Refund> refund = ArgumentCaptor.forClass(Refund.class);
        verify(refunds).save(refund.capture());
        assertThat(refund.getValue().getReason()).isEqualTo("PAID_AFTER_CANCEL");
        verify(outbox).enqueue(eq(EventTypes.PAYMENT_REFUNDED), eq(p.getBookingId()), any(PaymentRefunded.class));
        verify(outbox, never()).enqueue(eq(EventTypes.PAYMENT_COMPLETED), any(), any());
    }

    @Test
    void duplicatePaidEventsChangeNothing() throws Exception {
        Payment p = completed(ALICE, "pi_1");
        when(payments.findById(p.getId())).thenReturn(Optional.of(p));

        service.handlePaid(p.getId(), "pi_1");   // Stripe retried the same event
        service.handlePaid(p.getId(), "pi_2");   // paid twice – logged for a manual refund

        assertThat(p.getStatus()).isEqualTo(PaymentStatus.COMPLETED);
        assertThat(p.getStripePaymentIntent()).isEqualTo("pi_1");
        verify(stripe, never()).refund(any());
        verifyNoInteractions(outbox);
    }

    @Test
    void failedOnlyCountsWhileThePaymentIsPending() {
        Payment p = withCheckout(pending(ALICE));
        when(payments.findById(p.getId())).thenReturn(Optional.of(p));

        service.handleFailed(p.getId(), "Checkout expired");
        service.handleFailed(p.getId(), "Payment failed");   // already FAILED – ignored

        assertThat(p.getStatus()).isEqualTo(PaymentStatus.FAILED);
        assertThat(p.getFailureReason()).isEqualTo("Checkout expired");
        ArgumentCaptor<Object> data = ArgumentCaptor.forClass(Object.class);
        verify(outbox, times(1)).enqueue(eq(EventTypes.PAYMENT_FAILED), eq(p.getBookingId()), data.capture());
        assertThat(((PaymentFailed) data.getValue()).reason()).isEqualTo("Checkout expired");
    }

    @Test
    void unknownPaymentIdIsNotFound() {
        UUID unknown = UUID.randomUUID();
        when(payments.findById(unknown)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.handlePaid(unknown, "pi_1")).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> service.handleFailed(unknown, "x")).isInstanceOf(NotFoundException.class);
    }

    // ================================================================ dev mode

    @Test
    void devEndpointsSimulateSuccessAndFailure() {
        Payment ok = pending(ALICE);
        Payment ko = pending(ALICE);
        UUID unknown = UUID.randomUUID();
        lenient().when(payments.findByBookingId(ok.getBookingId())).thenReturn(Optional.of(ok));
        lenient().when(payments.findByBookingId(ko.getBookingId())).thenReturn(Optional.of(ko));
        lenient().when(payments.findByBookingId(unknown)).thenReturn(Optional.empty());
        lenient().when(payments.findById(ok.getId())).thenReturn(Optional.of(ok));
        lenient().when(payments.findById(ko.getId())).thenReturn(Optional.of(ko));

        assertThat(service.simulate(ok.getBookingId(), true).status()).isEqualTo(PaymentStatus.COMPLETED);
        assertThat(ok.getStripePaymentIntent()).isEqualTo("dev_pi_" + ok.getBookingId());

        PaymentResponse failed = service.simulate(ko.getBookingId(), false);
        assertThat(failed.status()).isEqualTo(PaymentStatus.FAILED);
        assertThat(failed.failureReason()).isEqualTo("Simulated failure");

        assertThatThrownBy(() -> service.simulate(unknown, true)).isInstanceOf(NotFoundException.class);
    }

    // ================================================================ queries

    @Test
    void stripeSessionIsFoundBySessionIdElseByBookingIdInTheMetadata() {
        Payment p = withCheckout(pending(ALICE));
        lenient().when(payments.findByStripeSessionId("cs_test_1")).thenReturn(Optional.of(p));
        lenient().when(payments.findByStripeSessionId("cs_unknown")).thenReturn(Optional.empty());
        when(payments.findByBookingId(p.getBookingId())).thenReturn(Optional.of(p));

        assertThat(service.findForStripeSession("cs_test_1", null)).contains(p);
        assertThat(service.findForStripeSession("cs_unknown", p.getBookingId().toString())).contains(p);
        assertThat(service.findForStripeSession("cs_unknown", "not-a-uuid")).isEmpty();
        assertThat(service.findForStripeSession(null, null)).isEmpty();
    }

    @Test
    void adminListIsLimitedTo1To500AndCanFilterByStatus() {
        when(payments.findAllByOrderByCreatedAtDesc(any(Limit.class))).thenReturn(List.of(pending(ALICE)));
        when(payments.findByStatusOrderByCreatedAtDesc(eq(PaymentStatus.COMPLETED), any(Limit.class)))
                .thenReturn(List.of());

        assertThat(service.list(null, 10_000)).hasSize(1);
        assertThat(service.list(PaymentStatus.COMPLETED, 0)).isEmpty();

        ArgumentCaptor<Limit> all = ArgumentCaptor.forClass(Limit.class);
        verify(payments).findAllByOrderByCreatedAtDesc(all.capture());
        assertThat(all.getValue().max()).isEqualTo(500);
        ArgumentCaptor<Limit> byStatus = ArgumentCaptor.forClass(Limit.class);
        verify(payments).findByStatusOrderByCreatedAtDesc(eq(PaymentStatus.COMPLETED), byStatus.capture());
        assertThat(byStatus.getValue().max()).isEqualTo(1);
    }

    @Test
    void myPaymentsAreMappedToResponses() {
        Payment p = withCheckout(pending(ALICE));
        when(payments.findByUserIdOrderByCreatedAtDesc(ALICE)).thenReturn(List.of(p));

        List<PaymentResponse> mine = service.getByUser(ALICE);

        assertThat(mine).singleElement().satisfies(r -> {
            assertThat(r.id()).isEqualTo(p.getId());
            assertThat(r.checkoutUrl()).isEqualTo(CHECKOUT_URL);
        });
    }

    // ================================================================ helpers

    private static Payment pending(UUID userId) {
        return new Payment(UUID.randomUUID(), userId, 13500, "DKK", NOW.plusSeconds(900));
    }

    private static Payment withCheckout(Payment p) {
        p.attachCheckout("cs_test_1", CHECKOUT_URL, NOW.plusSeconds(1800));
        return p;
    }

    private static Payment completed(UUID userId, String paymentIntent) {
        Payment p = pending(userId);
        p.markPaid(paymentIntent, "BF-20300101-TEST", null, NOW.minusSeconds(60));
        return p;
    }
}
