package bioflix.booking.metrics;

import bioflix.booking.entity.BookingStatus;
import bioflix.booking.outbox.OutboxEventRepository;
import bioflix.booking.repository.BookingRepository;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.stereotype.Component;

/**
 * Business metrics on /actuator/prometheus (Spring Boot binds every MeterBinder bean automatically).
 * <ul>
 *   <li>{@code bioflix_bookings{status="CONFIRMED"}} – bookings per status. Read from the database, so the value is
 *       right after a restart and the same in every pod (use {@code max} in Grafana, not {@code sum}).</li>
 *   <li>{@code bioflix_outbox_pending} – events not yet confirmed by RabbitMQ. Rises if RabbitMQ is down and
 *       falls back to 0 when the outbox relay catches up (same name as in user-service).</li>
 * </ul>
 * The gauges are only evaluated when Prometheus scrapes (every 15 s), so the count queries cost almost nothing.
 */
@Component
public class BookingMetrics implements MeterBinder {

    private final BookingRepository bookings;
    private final OutboxEventRepository outbox;

    public BookingMetrics(BookingRepository bookings, OutboxEventRepository outbox) {
        this.bookings = bookings;
        this.outbox = outbox;
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        for (BookingStatus status : BookingStatus.values()) {
            Gauge.builder("bioflix.bookings", bookings, repository -> repository.countByStatus(status))
                    .description("Bookings in bookings_db per status")
                    .tag("status", status.name())
                    .strongReference(true)
                    .register(registry);
        }
        Gauge.builder("bioflix.outbox.pending", outbox, OutboxEventRepository::countByPublishedAtIsNull)
                .description("Events in the outbox not yet confirmed by RabbitMQ")
                .strongReference(true)
                .register(registry);
    }
}
