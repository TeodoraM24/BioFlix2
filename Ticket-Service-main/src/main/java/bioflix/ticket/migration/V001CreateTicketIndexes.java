package bioflix.ticket.migration;

import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import io.mongock.api.annotations.ChangeUnit;
import io.mongock.api.annotations.Execution;
import io.mongock.api.annotations.RollbackExecution;
import org.bson.Document;

/** The indexes on tickets from the data model. */
@ChangeUnit(id = "v001-create-ticket-indexes", order = "001", author = "ticket-service")
public class V001CreateTicketIndexes {

    static final String COLLECTION = "tickets";

    @Execution
    public void execute(MongoDatabase db) {
        MongoCollection<Document> tickets = db.getCollection(COLLECTION);
        tickets.createIndex(Indexes.ascending("ticketNumber"),
                new IndexOptions().name("ticketNumber").unique(true));
        // a redelivered booking.confirmed can't create duplicates
        tickets.createIndex(Indexes.ascending("bookingId", "seat.row", "seat.number"),
                new IndexOptions().name("one_ticket_per_booked_seat").unique(true));
        tickets.createIndex(Indexes.compoundIndex(Indexes.ascending("userId"), Indexes.descending("startsAt")),
                new IndexOptions().name("my_tickets"));
        tickets.createIndex(Indexes.ascending("showtimeId", "status"),
                new IndexOptions().name("door_scanning"));
    }

    @RollbackExecution
    public void rollback(MongoDatabase db) {
        MongoCollection<Document> tickets = db.getCollection(COLLECTION);
        for (String index : new String[]{"ticketNumber", "one_ticket_per_booked_seat", "my_tickets", "door_scanning"}) {
            dropIfExists(tickets, index);
        }
    }

    static void dropIfExists(MongoCollection<Document> collection, String indexName) {
        for (Document index : collection.listIndexes()) {
            if (indexName.equals(index.getString("name"))) {
                collection.dropIndex(indexName);
                return;
            }
        }
    }
}
