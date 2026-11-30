package bioflix.notification.messaging;

import bioflix.notification.messaging.payload.UserEventData;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EventParserTest {

    private static final String EVENT_ID = "11111111-1111-1111-1111-000000000001";
    private static final String USER_ID = "a91e44f0-1111-4c55-9a43-5d1b7f0e9a21";

    private final EventParser parser = new EventParser(JsonMapper.builder().build());

    @Test
    void parsesTheEnvelope() {
        EventEnvelope event = parser.parse(message("""
                {"eventId":"%s","type":"user.registered","version":1,"occurredAt":"2026-11-01T10:00:00Z",
                 "producer":"user-service","correlationId":"c-1","extra":"ignored",
                 "data":{"userId":"%s","email":"anna@example.com"}}
                """.formatted(EVENT_ID, USER_ID), "user.registered"));

        assertThat(event.eventId()).isEqualTo(UUID.fromString(EVENT_ID));
        assertThat(event.type()).isEqualTo("user.registered");
        assertThat(event.occurredAt()).isEqualTo(Instant.parse("2026-11-01T10:00:00Z"));
        assertThat(event.producer()).isEqualTo("user-service");
        assertThat(parser.data(event, UserEventData.class).email()).isEqualTo("anna@example.com");
    }

    @Test
    void missingTypeFallsBackToRoutingKey() {
        EventEnvelope event = parser.parse(message("""
                {"eventId":"%s","data":{}}
                """.formatted(EVENT_ID), "booking.confirmed"));

        assertThat(event.type()).isEqualTo("booking.confirmed");
    }

    @Test
    void invalidJsonIsRejected() {
        assertThatThrownBy(() -> parser.parse(message("hello", "user.registered")))
                .isInstanceOf(InvalidEventException.class);
    }

    @Test
    void missingEventIdIsRejected() {
        assertThatThrownBy(() -> parser.parse(message("{\"type\":\"user.registered\"}", "user.registered")))
                .isInstanceOf(InvalidEventException.class)
                .hasMessageContaining("eventId");
    }

    @Test
    void newerVersionIsRejected() {
        assertThatThrownBy(() -> parser.parse(message("""
                {"eventId":"%s","type":"user.registered","version":2,"data":{}}
                """.formatted(EVENT_ID), "user.registered")))
                .isInstanceOf(InvalidEventException.class)
                .hasMessageContaining("version 2");
    }

    @Test
    void noTypeAndNoRoutingKeyIsRejected() {
        assertThatThrownBy(() -> parser.parse(message("{\"eventId\":\"%s\"}".formatted(EVENT_ID), null)))
                .isInstanceOf(InvalidEventException.class);
    }

    @Test
    void missingDataIsRejected() {
        EventEnvelope event = parser.parse(message("{\"eventId\":\"%s\",\"type\":\"user.registered\"}"
                .formatted(EVENT_ID), "user.registered"));

        assertThatThrownBy(() -> parser.data(event, UserEventData.class))
                .isInstanceOf(InvalidEventException.class)
                .hasMessageContaining("no data");
    }

    @Test
    void dataOfTheWrongShapeIsRejected() {
        EventEnvelope event = parser.parse(message("""
                {"eventId":"%s","type":"user.registered","data":{"userId":"not-a-uuid"}}
                """.formatted(EVENT_ID), "user.registered"));

        assertThatThrownBy(() -> parser.data(event, UserEventData.class))
                .isInstanceOf(InvalidEventException.class);
    }

    private static Message message(String body, String routingKey) {
        MessageProperties properties = new MessageProperties();
        properties.setReceivedRoutingKey(routingKey);
        return new Message(body.getBytes(StandardCharsets.UTF_8), properties);
    }
}
