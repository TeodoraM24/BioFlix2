package bioflix.booking.service;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.MDC;
import org.springframework.dao.OptimisticLockingFailureException;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/** One booking that can't be expired must not stop the job from expiring the others. */
@ExtendWith(MockitoExtension.class)
class BookingExpiryJobTest {

    @Mock BookingService bookingService;

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void expiresEveryBookingEvenIfOneConflictsOrFails() {
        UUID conflicting = UUID.randomUUID();
        UUID broken = UUID.randomUUID();
        UUID fine = UUID.randomUUID();
        when(bookingService.findExpiredPendingIds()).thenReturn(List.of(conflicting, broken, fine));

        List<String> correlationIds = new ArrayList<>();
        when(bookingService.expire(any())).thenAnswer(inv -> {
            UUID id = inv.getArgument(0);
            correlationIds.add(MDC.get(BookingService.CORRELATION_ID));
            if (id.equals(conflicting)) {
                // payment.completed changed the booking at the same moment
                throw new OptimisticLockingFailureException("version changed");
            }
            if (id.equals(broken)) {
                throw new IllegalStateException("unexpected");
            }
            return true;
        });

        new BookingExpiryJob(bookingService).expireBookings();

        verify(bookingService).expire(conflicting);
        verify(bookingService).expire(broken);
        verify(bookingService).expire(fine);
        // every log line for a booking carries its id, and the MDC is clean afterwards
        assertThat(correlationIds).containsExactly(conflicting.toString(), broken.toString(), fine.toString());
        assertThat(MDC.get(BookingService.CORRELATION_ID)).isNull();
    }

    @Test
    void nothingExpiredNothingDone() {
        when(bookingService.findExpiredPendingIds()).thenReturn(List.of());

        new BookingExpiryJob(bookingService).expireBookings();

        verify(bookingService).findExpiredPendingIds();
        verifyNoMoreInteractions(bookingService);
    }
}
