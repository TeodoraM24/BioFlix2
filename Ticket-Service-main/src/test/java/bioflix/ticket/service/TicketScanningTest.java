package bioflix.ticket.service;

import bioflix.ticket.dto.ScanRequest;
import bioflix.ticket.dto.TicketResponse;
import bioflix.ticket.entity.Ticket;
import bioflix.ticket.entity.TicketStatus;
import bioflix.ticket.exception.ConflictException;
import bioflix.ticket.exception.ForbiddenException;
import bioflix.ticket.exception.InvalidQrTokenException;
import bioflix.ticket.exception.NotFoundException;
import bioflix.ticket.security.Caller;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/** Scanning at the door: who may scan and which tickets are accepted. */
class TicketScanningTest extends TicketServiceTestBase {

    @Test
    void scanWithValidTokenMarksTicketScanned() {
        // Arrange
        Ticket ticket = existingTicket("b1", ALICE, "F7");
        ScanRequest request = new ScanRequest(ticket.getQrToken(), SHOW);

        // Act
        TicketResponse scanned = service.scan(request, ADMIN);

        // Assert
        assertThat(scanned.status()).isEqualTo(TicketStatus.SCANNED);
        assertThat(scanned.scannedAt()).isNotNull();
    }

    @Test
    void ticketCannotBeScannedTwice() {
        // Arrange
        Ticket ticket = existingTicket("b1", ALICE, "F7");
        service.scan(new ScanRequest(ticket.getQrToken(), null), ADMIN);

        // Act
        Throwable thrown = catchThrowable(() -> service.scan(new ScanRequest(ticket.getQrToken(), null), ADMIN));

        // Assert
        assertThat(thrown).isInstanceOf(ConflictException.class).hasMessageContaining("SCANNED");
    }

    @Test
    void concurrentScanThatLosesTheRaceIsRejected() {
        // Arrange: another pod scans the ticket after this scan has read it as VALID, but before it updates it
        Ticket ticket = existingTicket("b1", ALICE, "F7");
        when(ticketRepository.markScannedIfValid(eq(ticket.getId()), any())).thenAnswer(inv -> {
                    ticket.markScanned();   // the other scan wins
                    return 0L;
                });

        // Act
        Throwable thrown = catchThrowable(() -> service.scan(new ScanRequest(ticket.getQrToken(), null), ADMIN));

        // Assert
        assertThat(thrown).isInstanceOf(ConflictException.class).hasMessageContaining("SCANNED");
    }

    @Test
    void customerCannotScan() {
        // Arrange
        Ticket ticket = existingTicket("b1", ALICE, "F7");
        Caller customer = new Caller(ALICE, "CUSTOMER");

        // Act
        Throwable thrown = catchThrowable(() -> service.scan(new ScanRequest(ticket.getQrToken(), null), customer));

        // Assert
        assertThat(thrown).isInstanceOf(ForbiddenException.class);
    }

    @Test
    void callerWithoutRoleCannotScan() {
        // Arrange
        Ticket ticket = existingTicket("b1", ALICE, "F7");
        Caller noRole = new Caller(ALICE, null);

        // Act
        Throwable thrown = catchThrowable(() -> service.scan(new ScanRequest(ticket.getQrToken(), null), noRole));

        // Assert
        assertThat(thrown).isInstanceOf(ForbiddenException.class);
    }

    @Test
    void forgedTokenIsRejected() {
        // Arrange
        Ticket ticket = existingTicket("b1", ALICE, "F7");
        String forged = new QrTokenService("attacker-secret-attacker-secret-0000", JsonMapper.builder().build())
                .sign(ticket.getTicketNumber(), SHOW);

        // Act
        Throwable thrown = catchThrowable(() -> service.scan(new ScanRequest(forged, null), ADMIN));

        // Assert
        assertThat(thrown).isInstanceOf(InvalidQrTokenException.class);
    }

    @Test
    void ticketForAnotherShowtimeIsRejected() {
        // Arrange
        Ticket ticket = existingTicket("b1", ALICE, "F7");
        ScanRequest atWrongDoor = new ScanRequest(ticket.getQrToken(), "another-showtime");

        // Act
        Throwable thrown = catchThrowable(() -> service.scan(atWrongDoor, ADMIN));

        // Assert
        assertThat(thrown).isInstanceOf(ConflictException.class).hasMessageContaining("another showtime");
    }

    @Test
    void voidTicketCannotBeScanned() {
        // Arrange
        Ticket ticket = existingTicket("b1", ALICE, "F7");
        service.voidTickets("b1", "USER");

        // Act
        Throwable thrown = catchThrowable(() -> service.scan(new ScanRequest(ticket.getQrToken(), null), ADMIN));

        // Assert
        assertThat(thrown).isInstanceOf(ConflictException.class).hasMessageContaining("VOID");
    }

    @Test
    void validlySignedTokenForUnknownTicketIsNotFound() {
        // Arrange
        String token = qrTokens.sign("TK-NOPE-NOPE", SHOW);

        // Act
        Throwable thrown = catchThrowable(() -> service.scan(new ScanRequest(token, null), ADMIN));

        // Assert
        assertThat(thrown).isInstanceOf(NotFoundException.class);
    }

    @ParameterizedTest(name = "scanner showtime \"{0}\" means no showtime check")
    @NullAndEmptySource
    @ValueSource(strings = {" ", "\t"})
    void blankScannerShowtimeSkipsTheShowtimeCheck(String scannerShowtime) {
        // Arrange
        Ticket ticket = existingTicket("b1", ALICE, "F7");

        // Act
        TicketResponse scanned = service.scan(new ScanRequest(ticket.getQrToken(), scannerShowtime), ADMIN);

        // Assert
        assertThat(scanned.status()).isEqualTo(TicketStatus.SCANNED);
    }

    @ParameterizedTest(name = "a {0} ticket cannot be scanned")
    @EnumSource(value = TicketStatus.class, names = {"SCANNED", "VOID"})
    void onlyValidTicketsCanBeScanned(TicketStatus status) {
        // Arrange
        Ticket ticket = existingTicket("b1", ALICE, "F7");
        if (status == TicketStatus.SCANNED) {
            ticket.markScanned();
        } else {
            ticket.markVoid();
        }

        // Act
        Throwable thrown = catchThrowable(() -> service.scan(new ScanRequest(ticket.getQrToken(), null), ADMIN));

        // Assert
        assertThat(thrown).isInstanceOf(ConflictException.class).hasMessageContaining(status.name());
    }
}
