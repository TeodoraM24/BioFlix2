package bioflix.payment.metrics;

import bioflix.payment.entity.PaymentStatus;
import bioflix.payment.outbox.OutboxEventRepository;
import bioflix.payment.repository.PaymentRepository;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.stereotype.Component;

/**
 * Business metrics on /actuator/prometheus (Spring Boot binds every MeterBinder bean automatically).
 * <ul>
 *   <li>{@code bioflix_payments{status="COMPLETED"}} – payments per status (PENDING, COMPLETED, FAILED, CANCELLED,
 *       REFUNDED). Read from the database, so the value is the same in every pod (use {@code max} in Grafana).</li>
 *   <li>{@code bioflix_outbox_pending} – events not yet confirmed by RabbitMQ (same name as in user-service).</li>
 * </ul>
 * The gauges are only evaluated when Prometheus scrapes (every 15 s).
 */
@Component
public class PaymentMetrics implements MeterBinder {

    private final PaymentRepository payments;
    private final OutboxEventRepository outbox;

    public PaymentMetrics(PaymentRepository payments, OutboxEventRepository outbox) {
        this.payments = payments;
        this.outbox = outbox;
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        for (PaymentStatus status : PaymentStatus.values()) {
            Gauge.builder("bioflix.payments", payments, repository -> repository.countByStatus(status))
                    .description("Payments in payments_db per status")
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
