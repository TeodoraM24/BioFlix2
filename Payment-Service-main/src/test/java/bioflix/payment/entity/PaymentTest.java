package bioflix.payment.entity;

import bioflix.payment.dto.PaymentResponse;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Payment state changes and what the client is allowed to see – plain unit tests, no Spring. */
class PaymentTest {

    private static final Instant NOW = Instant.parse("2030-01-01T18:00:00Z");

    private static Payment pending() {
        return new Payment(UUID.randomUUID(), UUID.randomUUID(), 13500, "DKK", NOW.plusSeconds(900));
    }

    @Test
    void newPaymentIsPendingWithoutCheckout() {
        Payment p = pending();

        assertThat(p.getStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(p.getId()).isNotNull();
        assertThat(p.hasOpenCheckout(NOW)).isFalse();
    }

    @Test
    void checkoutIsOpenUntilItExpires() {
        Payment p = pending();
        p.attachCheckout("cs_1", "https://checkout.stripe.com/c/pay/cs_1", NOW.plusSeconds(1800));

        assertThat(p.hasOpenCheckout(NOW)).isTrue();
        assertThat(p.hasOpenCheckout(NOW.plusSeconds(1800))).isFalse();   // exactly at expiry it is closed
        assertThat(p.getStripeSessionId()).isEqualTo("cs_1");
    }

    @Test
    void paidStoresReceiptAndClosesTheCheckoutLink() {
        Payment p = pending();
        p.attachCheckout("cs_1", "https://checkout.stripe.com/c/pay/cs_1", NOW.plusSeconds(1800));

        p.markPaid("pi_1", "BF-20300101-ABCDEF12", "https://pay.stripe.com/receipts/1", NOW);

        assertThat(p.getStatus()).isEqualTo(PaymentStatus.COMPLETED);
        assertThat(p.getStripePaymentIntent()).isEqualTo("pi_1");
        assertThat(p.getReceiptNumber()).isEqualTo("BF-20300101-ABCDEF12");
        assertThat(p.getReceiptUrl()).isEqualTo("https://pay.stripe.com/receipts/1");
        assertThat(p.getCompletedAt()).isEqualTo(NOW);
        assertThat(p.getCheckoutUrl()).isNull();
        assertThat(p.hasOpenCheckout(NOW)).isFalse();
    }

    @Test
    void failureReasonIsCutTo500Characters() {
        Payment p = pending();

        p.markFailed("x".repeat(800));

        assertThat(p.getStatus()).isEqualTo(PaymentStatus.FAILED);
        assertThat(p.getFailureReason()).hasSize(500);

        Payment noReason = pending();
        noReason.markFailed(null);
        assertThat(noReason.getFailureReason()).isNull();
    }

    @Test
    void cancelledAndRefunded() {
        Payment cancelled = pending();
        cancelled.attachCheckout("cs_1", "https://checkout.stripe.com/c/pay/cs_1", NOW.plusSeconds(1800));
        cancelled.markCancelled();
        assertThat(cancelled.getStatus()).isEqualTo(PaymentStatus.CANCELLED);
        assertThat(cancelled.getCheckoutUrl()).isNull();

        Payment refunded = pending();
        refunded.markPaid("pi_1", "BF-1", null, NOW);
        refunded.markRefunded();
        assertThat(refunded.getStatus()).isEqualTo(PaymentStatus.REFUNDED);
    }

    @Test
    void refundCopiesAmountAndCurrencyFromThePayment() {
        Payment p = pending();

        Refund refund = new Refund(p, "re_1", Refund.Reason.PAID_AFTER_CANCEL, NOW);

        assertThat(refund.getPaymentId()).isEqualTo(p.getId());
        assertThat(refund.getAmount()).isEqualTo(13500);
        assertThat(refund.getCurrency()).isEqualTo("DKK");
        assertThat(refund.getReason()).isEqualTo("PAID_AFTER_CANCEL");
        assertThat(refund.getStripeRefundId()).isEqualTo("re_1");
        assertThat(refund.getCreatedAt()).isEqualTo(NOW);
    }

    @Test
    void responseOnlyShowsTheCheckoutLinkWhilePendingAndOpen() {
        Payment p = pending();
        p.attachCheckout("cs_1", "https://checkout.stripe.com/c/pay/cs_1", NOW.plusSeconds(1800));

        assertThat(PaymentResponse.from(p, NOW).checkoutUrl()).isEqualTo("https://checkout.stripe.com/c/pay/cs_1");
        assertThat(PaymentResponse.from(p, NOW).checkoutExpiresAt()).isEqualTo(NOW.plusSeconds(1800));
        assertThat(PaymentResponse.from(p, NOW.plusSeconds(3600)).checkoutUrl()).isNull();      // link expired

        p.markFailed("Checkout expired");
        PaymentResponse failed = PaymentResponse.from(p, NOW);
        assertThat(failed.checkoutUrl()).isNull();
        assertThat(failed.status()).isEqualTo(PaymentStatus.FAILED);
        assertThat(failed.failureReason()).isEqualTo("Checkout expired");
    }

    @Test
    void timestampsAreSetWhenSaved() {
        Payment p = pending();

        p.onCreate();
        assertThat(p.getCreatedAt()).isNotNull().isEqualTo(p.getUpdatedAt());
        p.onUpdate();
        assertThat(p.getUpdatedAt()).isAfterOrEqualTo(p.getCreatedAt());
    }
}
