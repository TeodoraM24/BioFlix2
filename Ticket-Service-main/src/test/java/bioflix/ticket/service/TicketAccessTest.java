package bioflix.ticket.service;

import bioflix.ticket.dto.TicketResponse;
import bioflix.ticket.entity.Ticket;
import bioflix.ticket.exception.NotFoundException;
import bioflix.ticket.security.Caller;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Reading tickets and QR codes: owners and admins only, others get 404. */
class TicketAccessTest extends TicketServiceTestBase {

    @Test
    void ownerCanSeeTheirTicketsForABooking() {
        // Arrange
        existingTicket("b1", ALICE, "F7");

        // Act
        List<TicketResponse> tickets = service.getByBooking("b1", new Caller(ALICE, "CUSTOMER"));

        // Assert
        assertThat(tickets).singleElement().satisfies(t -> assertThat(t.seat().label()).isEqualTo("F7"));
    }

    @Test
    void adminCanSeeAnyonesBooking() {
        // Arrange
        existingTicket("b1", ALICE, "F7");

        // Act
        List<TicketResponse> tickets = service.getByBooking("b1", ADMIN);

        // Assert
        assertThat(tickets).hasSize(1);
    }

    @Test
    void otherUsersBookingIsNotFound() {
        // Arrange
        existingTicket("b1", ALICE, "F7");

        // Act
        Throwable thrown = catchThrowable(() -> service.getByBooking("b1", new Caller(BOB, null)));

        // Assert
        assertThat(thrown).isInstanceOf(NotFoundException.class);
    }

    @Test
    void otherUsersTicketIsNotFound() {
        // Arrange
        Ticket ticket = existingTicket("b1", ALICE, "F7");

        // Act
        Throwable thrown = catchThrowable(() -> service.getById(ticket.getId(), new Caller(BOB, null)));

        // Assert
        assertThat(thrown).isInstanceOf(NotFoundException.class);
    }

    @Test
    void qrCodeIsDrawnFromTheSignedToken() {
        // Arrange
        Ticket ticket = existingTicket("b1", ALICE, "F7");

        // Act
        byte[] png = service.getQrCode(ticket.getId(), new Caller(ALICE, null));

        // Assert
        assertThat(png).isNotEmpty();
        verify(qrCodeGenerator).generatePng(ticket.getQrToken());
    }

    @Test
    void otherUsersQrCodeIsNotFound() {
        // Arrange
        Ticket ticket = existingTicket("b1", ALICE, "F7");

        // Act
        Throwable thrown = catchThrowable(() -> service.getQrCode(ticket.getId(), new Caller(BOB, null)));

        // Assert
        assertThat(thrown).isInstanceOf(NotFoundException.class);
    }

    @Test
    void bookingWithoutTicketsYetIsEmpty() {
        // Arrange
        Caller alice = new Caller(ALICE, null);

        // Act
        List<TicketResponse> tickets = service.getByBooking("b9", alice);

        // Assert
        assertThat(tickets).isEmpty();
    }

    @Test
    void unknownTicketIsNotFound() {
        // Arrange
        when(ticketRepository.findById("nope")).thenReturn(Optional.empty());

        // Act
        Throwable thrown = catchThrowable(() -> service.getById("nope", ADMIN));

        // Assert
        assertThat(thrown).isInstanceOf(NotFoundException.class);
    }
}
