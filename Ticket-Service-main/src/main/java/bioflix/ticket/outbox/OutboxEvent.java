package bioflix.ticket.outbox;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

/**
 * Outbox: events waiting to be published to RabbitMQ by {@link OutboxRelay}.
 * payload is the full envelope as JSON. One ticket.issued per booking (unique eventType + aggregateId).
 * Indexes: see migration.V002CreateOutboxIndexes.
 */
@Document(collection = "outbox_events")
public class OutboxEvent {

    @Id
    private String id;

    private String eventId;

    private String eventType;     // also the routing key
    private String aggregateId;   // bookingId
    private String payload;
    private Instant createdAt;
    private Instant publishedAt;

    public OutboxEvent() {
    }

    public OutboxEvent(String eventId, String eventType, String aggregateId, String payload) {
        this.eventId = eventId;
        this.eventType = eventType;
        this.aggregateId = aggregateId;
        this.payload = payload;
        this.createdAt = Instant.now();
    }

    public void markPublished() {
        this.publishedAt = Instant.now();
    }

    public String getId() { return id; }
    public String getEventId() { return eventId; }
    public String getEventType() { return eventType; }
    public String getAggregateId() { return aggregateId; }
    public String getPayload() { return payload; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getPublishedAt() { return publishedAt; }
}
