package bioflix.payment.metrics;

import bioflix.payment.entity.PaymentStatus;
import bioflix.payment.outbox.OutboxEventRepository;
import bioflix.payment.repository.PaymentRepository;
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
class PaymentMetricsTest {

    @Mock PaymentRepository payments;
    @Mock OutboxEventRepository outbox;

    @Test
    void paymentsPerStatusAndPendingOutboxComeFromTheDatabase() {
        lenient().when(payments.countByStatus(any())).thenReturn(0L);
        lenient().when(payments.countByStatus(PaymentStatus.COMPLETED)).thenReturn(4L);
        lenient().when(payments.countByStatus(PaymentStatus.REFUNDED)).thenReturn(1L);
        when(outbox.countByPublishedAtIsNull()).thenReturn(2L);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();

        new PaymentMetrics(payments, outbox).bindTo(registry);

        assertThat(registry.get("bioflix.payments").tag("status", "COMPLETED").gauge().value()).isEqualTo(4.0);
        assertThat(registry.get("bioflix.payments").tag("status", "REFUNDED").gauge().value()).isEqualTo(1.0);
        assertThat(registry.get("bioflix.payments").tag("status", "FAILED").gauge().value()).isZero();
        assertThat(registry.get("bioflix.payments").gauges()).hasSize(PaymentStatus.values().length);
        assertThat(registry.get("bioflix.outbox.pending").gauge().value()).isEqualTo(2.0);
    }
}
