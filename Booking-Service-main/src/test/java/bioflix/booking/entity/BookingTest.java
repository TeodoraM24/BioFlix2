package bioflix.booking.entity;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The booking state machine (PENDING_PAYMENT → CONFIRMED / CANCELLED / EXPIRED) – plain unit tests, no Spring. */
class BookingTest {

    private static final Instant NOW = Instant.parse("2030-01-01T18:00:00Z");
    private static final Instant STARTS = Instant.parse("2030-01-01T19:00:00Z");

    private static Booking booking() {
        Booking b = new Booking(UUID.randomUUID(), "66f000000000000000000c01", "Dune: Part Two", "Sal 1",
                STARTS, "DKK", NOW.plusSeconds(15 * 60));
        b.addSeat("F", 7, "STANDARD", 13500);
        b.addSeat("F", 8, "VIP", 17500);
        return b;
    }

    @Test
    void newBookingIsPendingAndSumsTheSeatPrices() {
        Booking b = booking();

        assertThat(b.getStatus()).isEqualTo(BookingStatus.PENDING_PAYMENT);
        assertThat(b.getTotalAmount()).isEqualTo(31000);
        assertThat(b.getSeats()).hasSize(2).noneMatch(BookingSeat::isReleased);
        assertThat(b.getSeats().get(0).getShowtimeId()).isEqualTo("66f000000000000000000c01");
        assertThat(b.isPaid()).isFalse();
    }

    @Test
    void seatListCannotBeChangedFromOutside() {
        Booking b = booking();
        assertThatThrownBy(() -> b.getSeats().clear()).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void paidAndConfirmed() {
        Booking b = booking();
        UUID paymentId = UUID.randomUUID();

        b.markPaid(paymentId, NOW);
        b.confirm(NOW);

        assertThat(b.isPaid()).isTrue();
        assertThat(b.getPaymentId()).isEqualTo(paymentId);
        assertThat(b.getStatus()).isEqualTo(BookingStatus.CONFIRMED);
        assertThat(b.getConfirmedAt()).isEqualTo(NOW);
        assertThat(b.getSeats()).noneMatch(BookingSeat::isReleased);
    }

    @Test
    void cancellingReleasesTheSeats() {
        Booking b = booking();

        b.cancel(CancelReason.USER, NOW);

        assertThat(b.getStatus()).isEqualTo(BookingStatus.CANCELLED);
        assertThat(b.getCancelReason()).isEqualTo(CancelReason.USER);
        assertThat(b.getCancelledAt()).isEqualTo(NOW);
        assertThat(b.getSeats()).allMatch(BookingSeat::isReleased);
    }

    @Test
    void aConfirmedBookingCanStillBeCancelled() {
        Booking b = booking();
        b.confirm(NOW);

        b.cancel(CancelReason.SHOWTIME_CANCELLED, NOW);

        assertThat(b.getStatus()).isEqualTo(BookingStatus.CANCELLED);
        assertThat(b.getSeats()).allMatch(BookingSeat::isReleased);
    }

    @Test
    void expiringReleasesTheSeatsWithReasonExpired() {
        Booking b = booking();

        b.expire(NOW);

        assertThat(b.getStatus()).isEqualTo(BookingStatus.EXPIRED);
        assertThat(b.getCancelReason()).isEqualTo(CancelReason.EXPIRED);
        assertThat(b.getSeats()).allMatch(BookingSeat::isReleased);
    }

    @Test
    void illegalTransitionsAreRejected() {
        Booking cancelled = booking();
        cancelled.cancel(CancelReason.USER, NOW);
        assertThatThrownBy(() -> cancelled.cancel(CancelReason.USER, NOW))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("already CANCELLED");
        assertThatThrownBy(() -> cancelled.confirm(NOW)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> cancelled.expire(NOW)).isInstanceOf(IllegalStateException.class);

        Booking confirmed = booking();
        confirmed.confirm(NOW);
        assertThatThrownBy(() -> confirmed.confirm(NOW)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> confirmed.expire(NOW)).isInstanceOf(IllegalStateException.class);

        Booking expired = booking();
        expired.expire(NOW);
        assertThatThrownBy(() -> expired.cancel(CancelReason.USER, NOW)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void expiresExactlyAtTheHoldTime() {
        Booking b = booking();

        assertThat(b.isExpiredAt(NOW)).isFalse();
        assertThat(b.isExpiredAt(b.getExpiresAt())).isTrue();
        assertThat(b.isExpiredAt(b.getExpiresAt().plusSeconds(1))).isTrue();
    }

    @Test
    void onlyPendingAndConfirmedHoldSeats() {
        assertThat(BookingStatus.PENDING_PAYMENT.isActive()).isTrue();
        assertThat(BookingStatus.CONFIRMED.isActive()).isTrue();
        assertThat(BookingStatus.CANCELLED.isActive()).isFalse();
        assertThat(BookingStatus.EXPIRED.isActive()).isFalse();
    }

    @Test
    void timestampsAreSetWhenSaved() {
        Booking b = booking();
        b.setIdempotencyKey("key-1");

        b.onCreate();
        assertThat(b.getCreatedAt()).isNotNull().isEqualTo(b.getUpdatedAt());
        b.onUpdate();
        assertThat(b.getUpdatedAt()).isAfterOrEqualTo(b.getCreatedAt());
        assertThat(b.getIdempotencyKey()).isEqualTo("key-1");
    }
}
