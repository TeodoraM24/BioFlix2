package bioflix.catalog.grpc;

import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

class CorrelationIdServerInterceptorTest {

    private final CorrelationIdServerInterceptor interceptor = new CorrelationIdServerInterceptor();

    /** Runs a call through the interceptor and returns the correlationId the service method would see. */
    @SuppressWarnings("unchecked")
    private String idSeenByService(Metadata headers) {
        AtomicReference<String> seen = new AtomicReference<>();
        ServerCallHandler<String, String> handler = (call, h) -> {
            seen.set(CorrelationIdServerInterceptor.current());
            return new ServerCall.Listener<>() { };
        };
        interceptor.interceptCall(mock(ServerCall.class), headers, handler);
        return seen.get();
    }

    private static Metadata headers(String correlationId) {
        Metadata headers = new Metadata();
        headers.put(CorrelationIdServerInterceptor.HEADER, correlationId);
        return headers;
    }

    @Test
    @DisplayName("The correlationId booking sends as x-correlation-id is used")
    void usesIncomingCorrelationId() {
        String id = "3f2b6c1e-8a4d-4f7e-9b1a-2c5d8e7f6a90";

        assertEquals(id, idSeenByService(headers(id)));
    }

    @Test
    @DisplayName("Without x-correlation-id a new grpc-... id is generated")
    void generatesIdWhenMissing() {
        assertTrue(idSeenByService(new Metadata()).matches("grpc-[0-9a-f]{8}"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"has space", "semi;colon", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"})
    @DisplayName("An unsafe or too long x-correlation-id is ignored, like the HTTP header")
    void ignoresUnsafeCorrelationId(String unsafe) {
        assertTrue(idSeenByService(headers(unsafe)).matches("grpc-[0-9a-f]{8}"));
    }

    @Test
    @DisplayName("Outside a gRPC call current() still returns an id")
    void currentOutsideCall() {
        assertTrue(CorrelationIdServerInterceptor.current().startsWith("grpc-"));
    }
}
