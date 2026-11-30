package bioflix.notification.service;

import bioflix.notification.messaging.payload.BookingCancelledData;
import bioflix.notification.messaging.payload.PaymentRefundedData;
import bioflix.notification.messaging.payload.SeatData;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class NotificationTemplatesTest {

    private final NotificationTemplates templates = new NotificationTemplates(new QrCodeGenerator());
    private final JsonMapper jsonMapper = JsonMapper.builder().build();

    @Test
    void moneyIsFormattedFromMinorUnits() {
        assertThat(MessageFormatter.money(31000L, "DKK")).isEqualTo("310,00 DKK");
        assertThat(MessageFormatter.money(5L, null)).isEqualTo("0,05 DKK");
        assertThat(MessageFormatter.money(-1550L, "EUR")).isEqualTo("-15,50 EUR");
        assertThat(MessageFormatter.money(null, "DKK")).isEqualTo("-");
    }

    @Test
    void seatsAndGreeting() {
        assertThat(MessageFormatter.seats(List.of(new SeatData("F", 7, null, null), new SeatData("F", 8, null, null))))
                .isEqualTo("Række F sæde 7, Række F sæde 8");
        assertThat(MessageFormatter.seats(List.of())).isEqualTo("-");
        assertThat(MessageFormatter.greeting(null)).isEqualTo("Hej,");
        assertThat(MessageFormatter.greeting("Anna")).isEqualTo("Hej Anna,");
    }

    @Test
    void dateTimeIsShownInDanishTime() {
        assertThat(MessageFormatter.dateTime(Instant.parse("2026-12-01T19:00:00Z"))).contains("kl. 20:00");
    }

    @Test
    void cancelledAndPaidPromisesARefund() {
        RenderedMessage message = templates.bookingCancelled(cancelled("PAYMENT_FAILED", true), "Anna");

        assertThat(message.body()).contains("fordi betalingen gik ikke igennem").contains("refunderet");
        assertThat(message.smsText()).contains("b-1");
    }

    @Test
    void cancelledAndNotPaidSaysNothingWasCharged() {
        RenderedMessage message = templates.bookingCancelled(cancelled("EXPIRED", false), "Anna");

        assertThat(message.body()).contains("ikke blevet trukket");
    }

    @Test
    void unknownCancelReasonIsLeftOut() {
        RenderedMessage message = templates.bookingCancelled(cancelled("SOMETHING_NEW", null), null);

        assertThat(message.body()).contains("er blevet annulleret.").doesNotContain("fordi");
    }

    @Test
    void refundShowsTheAmount() {
        PaymentRefundedData data = jsonMapper.readValue("""
                {"bookingId":"b-1","amount":31000,"currency":"DKK"}
                """, PaymentRefundedData.class);

        assertThat(templates.paymentRefunded(data, "Anna").body()).contains("310,00 DKK").contains("b-1");
    }

    @Test
    void qrCodeIsAPng() {
        byte[] png = new QrCodeGenerator().png("signed-token");

        assertThat(png).startsWith((byte) 0x89, (byte) 'P', (byte) 'N', (byte) 'G');
    }

    private static BookingCancelledData cancelled(String reason, Boolean wasPaid) {
        return new BookingCancelledData("b-1", null, reason, wasPaid, null, "Dune", null);
    }
}
