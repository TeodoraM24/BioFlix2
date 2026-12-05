package bioflix.payment.stripe;

import bioflix.payment.entity.Payment;
import com.stripe.Stripe;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * StripeGateway without calling Stripe: dev mode (STRIPE_ENABLED=false), start-up checks, and webhook
 * signature verification with webhooks we sign ourselves exactly the way Stripe does (HMAC-SHA256).
 */
class StripeGatewayTest {

    private static final Instant NOW = Instant.parse("2030-01-01T18:00:00Z");
    private static final String WEBHOOK_SECRET = "whsec_test_bioflix";

    private String apiKeyBefore;

    @BeforeEach
    void rememberApiKey() {
        apiKeyBefore = Stripe.apiKey;
    }

    @AfterEach
    void restoreApiKey() {
        Stripe.apiKey = apiKeyBefore;
    }

    private static StripeProperties props(boolean enabled, String secretKey, String webhookSecret, Duration validFor) {
        return new StripeProperties(enabled, secretKey, webhookSecret,
                "http://localhost:5173/bookings/{BOOKING_ID}?paid=true",
                "http://localhost:5173/bookings/{BOOKING_ID}", validFor);
    }

    private static Payment payment() {
        return new Payment(UUID.randomUUID(), UUID.randomUUID(), 13500, "DKK", NOW.plusSeconds(900));
    }

    // ================================================================ dev mode

    @Test
    void devModeNeverCallsStripe() throws Exception {
        StripeGateway dev = new StripeGateway(props(false, null, null, Duration.ofMinutes(45)));
        Payment p = payment();

        assertThatCode(dev::init).doesNotThrowAnyException();
        assertThat(dev.isEnabled()).isFalse();

        StripeGateway.CheckoutSession session = dev.createCheckoutSession(p, "BioFlix booking", NOW);
        assertThat(session.id()).startsWith("dev_cs_");
        assertThat(session.url()).isEqualTo("http://localhost:8084/api/v1/payments/dev/" + p.getBookingId());
        assertThat(session.expiresAt()).isEqualTo(NOW.plus(Duration.ofMinutes(45)));

        assertThat(dev.refund(p)).isEqualTo("dev_re_" + p.getId());
        assertThat(dev.expireCheckoutSession("cs_anything")).isTrue();
        assertThat(dev.receiptUrl("pi_anything")).isNull();
    }

    @Test
    void checkoutLinkIsValidForAtLeastStripesMinimumOf30Minutes() throws Exception {
        StripeGateway dev = new StripeGateway(props(false, null, null, Duration.ofMinutes(5)));

        assertThat(dev.createCheckoutSession(payment(), "x", NOW).expiresAt()).isEqualTo(NOW.plus(Duration.ofMinutes(30)));
    }

    @Test
    void missingIdsAreHandledWithoutCallingStripe() throws Exception {
        StripeGateway enabled = new StripeGateway(props(true, "sk_test_x", WEBHOOK_SECRET, null));

        assertThat(enabled.isEnabled()).isTrue();
        assertThat(enabled.expireCheckoutSession(null)).isTrue();
        assertThat(enabled.receiptUrl(null)).isNull();
    }

    // ================================================================ start-up checks

    @Test
    void enabledWithoutKeysRefusesToStart() {
        StripeGateway noKey = new StripeGateway(props(true, "", WEBHOOK_SECRET, null));
        StripeGateway noWebhookSecret = new StripeGateway(props(true, "sk_test_x", null, null));

        assertThatThrownBy(noKey::init).isInstanceOf(IllegalStateException.class).hasMessageContaining("STRIPE_SECRET_KEY");
        assertThatThrownBy(noWebhookSecret::init).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void enabledWithKeysSetsTheStripeApiKey() {
        new StripeGateway(props(true, "sk_test_bioflix", WEBHOOK_SECRET, null)).init();
        assertThat(Stripe.apiKey).isEqualTo("sk_test_bioflix");

        // a live key is allowed but logged as a warning
        new StripeGateway(props(true, "sk_live_bioflix", WEBHOOK_SECRET, null)).init();
        assertThat(Stripe.apiKey).isEqualTo("sk_live_bioflix");
    }

    // ================================================================ webhooks

    @Test
    void signedCheckoutWebhookIsParsed() {
        StripeGateway gateway = new StripeGateway(props(true, "sk_test_x", WEBHOOK_SECRET, null));
        String bookingId = UUID.randomUUID().toString();
        String payload = event("evt_test_1", "checkout.session.completed",
                "{\"id\":\"cs_test_1\",\"object\":\"checkout.session\",\"payment_status\":\"paid\","
                        + "\"payment_intent\":\"pi_test_1\",\"metadata\":{\"bookingId\":\"" + bookingId + "\"}}");

        StripeGateway.WebhookEvent event = gateway.parseWebhook(payload, sign(payload, WEBHOOK_SECRET));

        assertThat(event.eventId()).isEqualTo("evt_test_1");
        assertThat(event.type()).isEqualTo("checkout.session.completed");
        assertThat(event.sessionId()).isEqualTo("cs_test_1");
        assertThat(event.paymentStatus()).isEqualTo("paid");
        assertThat(event.paymentIntentId()).isEqualTo("pi_test_1");
        assertThat(event.bookingId()).isEqualTo(bookingId);
        assertThat(event.isCheckoutSession()).isTrue();
    }

    @Test
    void checkoutWithoutMetadataHasNoBookingId() {
        StripeGateway gateway = new StripeGateway(props(true, "sk_test_x", WEBHOOK_SECRET, null));
        String payload = event("evt_test_2", "checkout.session.expired",
                "{\"id\":\"cs_test_2\",\"object\":\"checkout.session\",\"payment_status\":\"unpaid\"}");

        StripeGateway.WebhookEvent event = gateway.parseWebhook(payload, sign(payload, WEBHOOK_SECRET));

        assertThat(event.sessionId()).isEqualTo("cs_test_2");
        assertThat(event.bookingId()).isNull();
    }

    @Test
    void otherStripeObjectsAreNotCheckoutSessions() {
        StripeGateway gateway = new StripeGateway(props(true, "sk_test_x", WEBHOOK_SECRET, null));
        String payload = event("evt_test_3", "payment_intent.created",
                "{\"id\":\"pi_test_3\",\"object\":\"payment_intent\",\"amount\":13500,\"currency\":\"dkk\"}");

        StripeGateway.WebhookEvent event = gateway.parseWebhook(payload, sign(payload, WEBHOOK_SECRET));

        assertThat(event.eventId()).isEqualTo("evt_test_3");
        assertThat(event.isCheckoutSession()).isFalse();
    }

    @Test
    void forgedOrTamperedWebhooksAreRejected() {
        StripeGateway gateway = new StripeGateway(props(true, "sk_test_x", WEBHOOK_SECRET, null));
        String payload = event("evt_test_4", "checkout.session.completed",
                "{\"id\":\"cs_test_4\",\"object\":\"checkout.session\",\"payment_status\":\"paid\"}");

        // signed with somebody else's secret
        assertThatThrownBy(() -> gateway.parseWebhook(payload, sign(payload, "whsec_attacker")))
                .isInstanceOf(StripeGateway.InvalidSignatureException.class);
        // correct signature, but the body was changed afterwards
        String signature = sign(payload, WEBHOOK_SECRET);
        assertThatThrownBy(() -> gateway.parseWebhook(payload.replace("paid", "unpaid"), signature))
                .isInstanceOf(StripeGateway.InvalidSignatureException.class);
        // no usable signature header at all
        assertThatThrownBy(() -> gateway.parseWebhook(payload, "garbage"))
                .isInstanceOf(StripeGateway.InvalidSignatureException.class);
    }

    // ------------------------------------------------------------------ helpers

    private static String event(String id, String type, String objectJson) {
        return "{\"id\":\"" + id + "\",\"object\":\"event\",\"api_version\":\"" + Stripe.API_VERSION + "\","
                + "\"created\":" + Instant.now().getEpochSecond() + ",\"livemode\":false,"
                + "\"type\":\"" + type + "\",\"data\":{\"object\":" + objectJson + "}}";
    }

    /** The Stripe-Signature header: t=timestamp,v1=HMAC-SHA256(secret, "timestamp.payload") in hex. */
    private static String sign(String payload, String secret) {
        try {
            long timestamp = Instant.now().getEpochSecond();
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] digest = mac.doFinal((timestamp + "." + payload).getBytes(StandardCharsets.UTF_8));
            return "t=" + timestamp + ",v1=" + HexFormat.of().formatHex(digest);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
