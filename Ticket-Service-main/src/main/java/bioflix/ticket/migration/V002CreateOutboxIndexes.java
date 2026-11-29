package bioflix.ticket.migration;

import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import io.mongock.api.annotations.ChangeUnit;
import io.mongock.api.annotations.Execution;
import io.mongock.api.annotations.RollbackExecution;
import org.bson.Document;

/** Indexes on outbox_events. (processed_events and cancelled_bookings are keyed by _id, which is always unique.) */
@ChangeUnit(id = "v002-create-outbox-indexes", order = "002", author = "ticket-service")
public class V002CreateOutboxIndexes {

    static final String COLLECTION = "outbox_events";

    @Execution
    public void execute(MongoDatabase db) {
        MongoCollection<Document> outbox = db.getCollection(COLLECTION);
        outbox.createIndex(Indexes.ascending("eventId"), new IndexOptions().name("eventId").unique(true));
        // one ticket.issued per booking
        outbox.createIndex(Indexes.ascending("eventType", "aggregateId"),
                new IndexOptions().name("one_event_per_aggregate").unique(true));
        // the relay's "what is still unpublished?" query
        outbox.createIndex(Indexes.ascending("publishedAt", "createdAt"), new IndexOptions().name("unpublished"));
    }

    @RollbackExecution
    public void rollback(MongoDatabase db) {
        MongoCollection<Document> outbox = db.getCollection(COLLECTION);
        for (String index : new String[]{"eventId", "one_event_per_aggregate", "unpublished"}) {
            V001CreateTicketIndexes.dropIfExists(outbox, index);
        }
    }
}
