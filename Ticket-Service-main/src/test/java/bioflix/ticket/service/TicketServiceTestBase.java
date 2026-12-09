package bioflix.ticket.service;

import bioflix.ticket.entity.CancelledBooking;
import bioflix.ticket.entity.Ticket;
import bioflix.ticket.entity.TicketStatus;
import bioflix.ticket.messaging.BookingConfirmed;
import bioflix.ticket.messaging.BookingConfirmed.BookedSeat;
import bioflix.ticket.outbox.OutboxService;
import bioflix.ticket.repository.CancelledBookingRepository;
import bioflix.ticket.repository.TicketRepository;
import bioflix.ticket.security.Caller;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/**
 * Shared set-up for the TicketService unit tests. The repositories are mocks backed by in-memory lists,
 * so the tests read like they use a database without starting one.
 * The tests are split by use case: {@link TicketIssuingTest}, {@link TicketVoidingTest},
 * {@link TicketScanningTest} and {@link TicketAccessTest}.
 */
@ExtendWith(MockitoExtension.class)
abstract class TicketServiceTestBase {

    static final Instant START = Instant.parse("2026-12-01T19:00:00Z");
    static final String SHOW = "66f000000000000000000c01";
    static final String ALICE = "11111111-1111-4111-8111-111111111111";
    static final String BOB = "22222222-2222-4222-8222-222222222222";
    static final Caller ADMIN = new Caller("99999999-9999-4999-8999-999999999999", "ADMIN");

    @Mock TicketRepository ticketRepository;
    @Mock CancelledBookingRepository cancelledBookingRepository;
    @Mock QrCodeGenerator qrCodeGenerator;
    @Mock OutboxService outbox;

    final QrTokenService qrTokens = new QrTokenService("test-secret-test-secret-test-secret-0000", JsonMapper.builder().build());
    TicketService service;

    /** In-memory stand-in for the tickets and cancelled_bookings collections. */
    final List<Ticket> db = new ArrayList<>();
    final Set<String> cancelled = new HashSet<>();
    final AtomicInteger ids = new AtomicInteger();

    @BeforeEach
    void setUp() {
        service = new TicketService(ticketRepository, cancelledBookingRepository, new TicketNumberGenerator(),
                qrTokens, qrCodeGenerator, outbox);
        lenient().when(qrCodeGenerator.generatePng(anyString())).thenReturn(new byte[]{1, 2, 3});
        lenient().when(ticketRepository.insert(any(Ticket.class))).thenAnswer(inv -> {
            Ticket t = inv.getArgument(0);
            ReflectionTestUtils.setField(t, "id", "t" + ids.incrementAndGet());
            db.add(t);
            return t;
        });
        lenient().when(ticketRepository.save(any(Ticket.class))).thenAnswer(inv -> inv.getArgument(0));
        // Same semantics as the conditional MongoDB update: only a VALID ticket is changed.
        lenient().when(ticketRepository.markScannedIfValid(anyString(), any())).thenAnswer(inv -> {
            Ticket t = db.stream().filter(x -> x.getId().equals(inv.getArgument(0))).findFirst().orElse(null);
            if (t == null || t.getStatus() != TicketStatus.VALID) {
                return 0L;
            }
            t.markScanned();
            return 1L;
        });
        lenient().when(ticketRepository.findByBookingId(anyString())).thenAnswer(inv ->
                db.stream().filter(t -> t.getBookingId().equals(inv.getArgument(0))).toList());
        lenient().when(ticketRepository.findById(anyString())).thenAnswer(inv ->
                db.stream().filter(t -> t.getId().equals(inv.getArgument(0))).findFirst());
        lenient().when(ticketRepository.findByTicketNumber(anyString())).thenAnswer(inv ->
                db.stream().filter(t -> t.getTicketNumber().equals(inv.getArgument(0))).findFirst());
        lenient().when(cancelledBookingRepository.existsById(anyString())).thenAnswer(inv -> cancelled.contains(inv.<String>getArgument(0)));
        lenient().when(cancelledBookingRepository.save(any(CancelledBooking.class))).thenAnswer(inv -> {
            cancelled.add(inv.<CancelledBooking>getArgument(0).getBookingId());
            return inv.getArgument(0);
        });
    }

    static BookingConfirmed booking(String bookingId, String userId, String... seats) {
        List<BookedSeat> booked = new ArrayList<>();
        for (String s : seats) {
            booked.add(new BookedSeat(s.substring(0, 1), Integer.parseInt(s.substring(1)), "STANDARD", 13500));
        }
        return new BookingConfirmed(bookingId, userId, SHOW, "Dune", "Sal 1", START, booked);
    }

    /** Issues tickets for a booking and returns the first ticket – used to arrange tests. */
    Ticket existingTicket(String bookingId, String userId, String... seats) {
        service.issueTickets(booking(bookingId, userId, seats), bookingId);
        return db.stream().filter(t -> t.getBookingId().equals(bookingId)).findFirst().orElseThrow();
    }}
