package bioflix.ticket.repository;

import bioflix.ticket.entity.Ticket;
import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.data.mongodb.repository.Query;
import org.springframework.data.mongodb.repository.Update;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface TicketRepository extends MongoRepository<Ticket, String> {

    /**
     * Marks the ticket SCANNED only if it is still VALID, in one atomic MongoDB update.
     * Two scans of the same ticket at the same moment (also on two pods) can never both succeed:
     * the second one matches no document and gets 0 back.
     *
     * @return the number of tickets changed: 1 if this scan won, 0 if the ticket was no longer VALID
     */
    @Query("{ '_id': ?0, 'status': 'VALID' }")
    @Update("{ '$set': { 'status': 'SCANNED', 'scannedAt': ?1 } }")
    long markScannedIfValid(String id, Instant scannedAt);

    List<Ticket> findByBookingId(String bookingId);

    List<Ticket> findByUserIdOrderByStartsAtDesc(String userId);

    Optional<Ticket> findByTicketNumber(String ticketNumber);
}
