package bioflix.ticket.service;

import bioflix.ticket.dto.TicketResponse;
import bioflix.ticket.entity.Ticket;
import bioflix.ticket.entity.TicketStatus;
import bioflix.ticket.messaging.BookingConfirmed;
import bioflix.ticket.messaging.EventTypes;
import bioflix.ticket.messaging.TicketIssued;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** booking.confirmed: issuing tickets and queuing ticket.issued. */
class TicketIssuingTest extends TicketServiceTestBase {

    @Test
    void issuesOneTicketPerSeatWithNumberAndSignedToken() {
        // Arrange
        BookingConfirmed confirmed = booking("b1", ALICE, "F7", "F8");

        // Act
        List<TicketResponse> result = service.issueTickets(confirmed, "b1");

        // Assert
        assertThat(result).extracting(t -> t.seat().label()).containsExactly("F7", "F8");
        assertThat(result).allSatisfy(t -> {
            assertThat(t.status()).isEqualTo(TicketStatus.VALID);
            assertThat(t.ticketNumber()).matches("TK-....-....");
            assertThat(t.seat().type()).isEqualTo("STANDARD");
            assertThat(t.startsAt()).isEqualTo(START);
        });
        assertThat(db).allSatisfy(t ->
                assertThat(qrTokens.verify(t.getQrToken()).ticketNumber()).isEqualTo(t.getTicketNumber()));
    }

    @Test
    void queuesOneTicketIssuedWithTheDesignFields() {
        // Arrange
        BookingConfirmed confirmed = booking("b1", ALICE, "F7");
        ArgumentCaptor<Object> data = ArgumentCaptor.forClass(Object.class);

        // Act
        service.issueTickets(confirmed, "corr-1");

        // Assert
        verify(outbox).enqueueOnce(eq(EventTypes.TICKET_ISSUED), eq("b1"), eq("corr-1"), data.capture());
        TicketIssued issued = (TicketIssued) data.getValue();
        assertThat(issued.bookingId()).isEqualTo("b1");
        assertThat(issued.userId()).isEqualTo(ALICE);
        assertThat(issued.tickets()).singleElement().satisfies(t -> {
            assertThat(t.row()).isEqualTo("F");
            assertThat(t.number()).isEqualTo(7);
            assertThat(t.ticketNumber()).isEqualTo(db.getFirst().getTicketNumber());
            assertThat(t.qrToken()).isEqualTo(db.getFirst().getQrToken());
        });
    }

    @Test
    void redeliveryFillsInMissingSeatsWithoutDuplicates() {
        // Arrange
        service.issueTickets(booking("b1", ALICE, "F7"), "b1");   // e.g. crashed after the first seat

        // Act
        service.issueTickets(booking("b1", ALICE, "F7", "F8"), "b1");

        // Assert
        assertThat(db).extracting(t -> t.getSeat().label()).containsExactlyInAnyOrder("F7", "F8");
    }

    @Test
    void cancelledSeatCanBeTicketedForANewBooking() {
        // Arrange
        existingTicket("b1", ALICE, "F5");
        service.voidTickets("b1", "USER");

        // Act
        List<TicketResponse> newTickets = service.issueTickets(booking("b2", BOB, "F5"), "b2");

        // Assert
        assertThat(newTickets).singleElement().satisfies(t -> assertThat(t.status()).isEqualTo(TicketStatus.VALID));
        assertThat(db.getFirst().getStatus()).isEqualTo(TicketStatus.VOID);
    }

    @Test
    void confirmArrivingAfterCancelIssuesNothing() {
        // Arrange
        cancelled.add("b1");

        // Act
        List<TicketResponse> result = service.issueTickets(booking("b1", ALICE, "F7"), "b1");

        // Assert
        assertThat(result).isEmpty();
        assertThat(db).isEmpty();
        verify(outbox, never()).enqueueOnce(anyString(), anyString(), anyString(), any());
    }

    // ---------------------------------------------------------------- boundaries

    @ParameterizedTest(name = "{0} seat(s) give {0} ticket(s)")
    @ValueSource(ints = {1, 2, 10})
    void issuesExactlyOneTicketPerSeat(int seats) {
        // Arrange – 1 is the smallest booking, 10 the largest booking-service allows
        String[] labels = new String[seats];
        for (int i = 0; i < seats; i++) {
            labels[i] = "A" + (i + 1);
        }

        // Act
        List<TicketResponse> result = service.issueTickets(booking("b1", ALICE, labels), "b1");

        // Assert
        assertThat(result).hasSize(seats);
        assertThat(db).extracting(Ticket::getTicketNumber).doesNotHaveDuplicates();
    }

    @ParameterizedTest(name = "{0} ticket-number collision(s) -> still issued")
    @ValueSource(ints = {0, 1, 4})
    void ticketNumberCollisionsAreRetriedUpToTheLimit(int collisions) {
        // Arrange – the first numbers drawn are already taken; the limit is 5 attempts per seat
        useTicketNumbersThatCollide(collisions);

        // Act
        List<TicketResponse> result = service.issueTickets(booking("b1", ALICE, "F7"), "b1");

        // Assert
        assertThat(result).singleElement().satisfies(t -> assertThat(t.ticketNumber()).isEqualTo("TK-FREE-0001"));
    }

    @ParameterizedTest(name = "{0} ticket-number collisions -> gives up")
    @ValueSource(ints = {5, 6})
    void issuingGivesUpAfterFiveCollidingTicketNumbers(int collisions) {
        // Arrange
        useTicketNumbersThatCollide(collisions);

        // Act
        Throwable thrown = catchThrowable(() -> service.issueTickets(booking("b1", ALICE, "F7"), "b1"));

        // Assert – the message is retried by RabbitMQ and ends in the dead-letter queue if it keeps failing
        assertThat(thrown).isInstanceOf(IllegalStateException.class).hasMessageContaining("unique ticket number");
        assertThat(db).isEmpty();
    }

    /** The first {@code collisions} numbers hit the unique index; after that "TK-FREE-0001", "TK-FREE-0002", ... */
    private void useTicketNumbersThatCollide(int collisions) {
        AtomicInteger drawn = new AtomicInteger();
        TicketNumberGenerator numbers = new TicketNumberGenerator() {
            @Override
            public String next() {
                int n = drawn.incrementAndGet();
                return n <= collisions ? "TK-DUPE-%04d".formatted(n) : "TK-FREE-%04d".formatted(n - collisions);
            }
        };
        service = new TicketService(ticketRepository, cancelledBookingRepository, numbers, qrTokens, qrCodeGenerator, outbox);
        if (collisions > 0) {
            doThrow(new DuplicateKeyException("E11000 duplicate key: ticketNumber"))
                    .when(ticketRepository).insert(argThat((Ticket t) -> t.getTicketNumber().startsWith("TK-DUPE")));
        }
    }
}
