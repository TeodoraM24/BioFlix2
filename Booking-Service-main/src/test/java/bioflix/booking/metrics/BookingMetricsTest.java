package bioflix.booking.metrics;

import bioflix.booking.entity.BookingStatus;
import bioflix.booking.outbox.OutboxEventRepository;
import bioflix.booking.repository.BookingRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class BookingMetricsTest {

    @Mock BookingRepository bookings;
    @Mock OutboxEventRepository outbox;

    @Test
    void bookingsPerStatusAndPendingOutboxComeFromTheDatabase() {
        lenient().when(bookings.countByStatus(any())).thenReturn(0L);
        lenient().when(bookings.countByStatus(BookingStatus.CONFIRMED)).thenReturn(7L);
        lenient().when(bookings.countByStatus(BookingStatus.EXPIRED)).thenReturn(2L);
        when(outbox.countByPublishedAtIsNull()).thenReturn(3L);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();

        new BookingMetrics(bookings, outbox).bindTo(registry);

        assertThat(registry.get("bioflix.bookings").tag("status", "CONFIRMED").gauge().value()).isEqualTo(7.0);
        assertThat(registry.get("bioflix.bookings").tag("status", "EXPIRED").gauge().value()).isEqualTo(2.0);
        assertThat(registry.get("bioflix.bookings").tag("status", "PENDING_PAYMENT").gauge().value()).isZero();
        assertThat(registry.get("bioflix.bookings").gauges()).hasSize(BookingStatus.values().length);
        assertThat(registry.get("bioflix.outbox.pending").gauge().value()).isEqualTo(3.0);
    }

    @Test
    void theValueIsReadAgainOnEveryScrape() {
        when(outbox.countByPublishedAtIsNull()).thenReturn(5L, 0L);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        new BookingMetrics(bookings, outbox).bindTo(registry);

        assertThat(registry.get("bioflix.outbox.pending").gauge().value()).isEqualTo(5.0);   // RabbitMQ was down
        assertThat(registry.get("bioflix.outbox.pending").gauge().value()).isZero();         // relay caught up
    }
}
