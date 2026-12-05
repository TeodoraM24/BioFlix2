package bioflix.booking.client;

import bioflix.booking.service.BookingService;
import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.ClientCall;
import io.grpc.ClientInterceptor;
import io.grpc.ForwardingClientCall;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import org.slf4j.MDC;

/**
 * Sends the current correlationId (from the logging MDC) to catalog-service as gRPC metadata
 * {@code x-correlation-id} – the gRPC version of the X-Correlation-Id HTTP header. Then one request can be followed
 * in the logs of both services. Nothing is sent when there is no correlationId.
 * <p>
 * Works because the blocking stub starts the call on the caller's thread, where the MDC is set.
 */
public class CorrelationIdClientInterceptor implements ClientInterceptor {

    public static final Metadata.Key<String> CORRELATION_ID =
            Metadata.Key.of("x-correlation-id", Metadata.ASCII_STRING_MARSHALLER);

    @Override
    public <ReqT, RespT> ClientCall<ReqT, RespT> interceptCall(MethodDescriptor<ReqT, RespT> method,
                                                               CallOptions callOptions, Channel next) {
        return new ForwardingClientCall.SimpleForwardingClientCall<>(next.newCall(method, callOptions)) {
            @Override
            public void start(Listener<RespT> responseListener, Metadata headers) {
                String correlationId = MDC.get(BookingService.CORRELATION_ID);
                if (correlationId != null && !correlationId.isBlank()) {
                    headers.put(CORRELATION_ID, correlationId);
                }
                super.start(responseListener, headers);
            }
        };
    }
}
