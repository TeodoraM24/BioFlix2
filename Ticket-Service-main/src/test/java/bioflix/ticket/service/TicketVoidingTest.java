package bioflix.ticket.service;

import bioflix.ticket.entity.CancelledBooking;
import bioflix.ticket.entity.TicketStatus;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyIterable;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/** booking.cancelled: voiding tickets (the saga's compensating action). */
class TicketVoidingTest extends TicketServiceTestBase {

    @Test
    void voidMarksValidTicketsVoid() {
        // Arrange
        existingTicket("b1", ALICE, "F7");

        // Act
        service.voidTickets("b1", "USER");

        // Assert
        assertThat(db.getFirst().getStatus()).isEqualTo(TicketStatus.VOID);
        assertThat(db.getFirst().getVoidedAt()).isNotNull();
    }

    @Test
    void voidLeavesScannedTicketsAlone() {
        // Arrange
        existingTicket("b1", ALICE, "F7", "F8");
        db.get(1).markScanned();

        // Act
        service.voidTickets("b1", "SHOWTIME_CANCELLED");

        // Assert
        assertThat(db.get(0).getStatus()).isEqualTo(TicketStatus.VOID);
        assertThat(db.get(1).getStatus()).isEqualTo(TicketStatus.SCANNED);
    }

    @Test
    void voidIsIdempotent() {
        // Arrange
        existingTicket("b1", ALICE, "F7");
        service.voidTickets("b1", "USER");

        // Act
        service.voidTickets("b1", "USER");

        // Assert
        verify(cancelledBookingRepository).save(any(CancelledBooking.class));   // only once
        verify(ticketRepository, times(2)).saveAll(anyIterable());
        assertThat(db.getFirst().getStatus()).isEqualTo(TicketStatus.VOID);
    }
}
