package bioflix.catalog.grpc;

import bioflix.catalog.logging.RequestContextFilter;
import io.grpc.Context;
import io.grpc.Contexts;
import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import org.springframework.grpc.server.GlobalServerInterceptor;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Reads the correlationId that booking-service sends as gRPC metadata {@code x-correlation-id} (the gRPC version of
 * the X-Correlation-Id HTTP header), so one booking can be followed in the logs of both services.
 * <p>
 * The value is only used if it passes the same check as the HTTP header (see RequestContextFilter), so a caller cannot
 * forge log lines. It is stored in the gRPC Context, not directly in the MDC: gRPC may run the service method on
 * another thread than this interceptor, but the Context follows the call. CatalogGrpcService puts it into the MDC.
 */
@Component
@GlobalServerInterceptor
public class CorrelationIdServerInterceptor implements ServerInterceptor {

    public static final Metadata.Key<String> HEADER =
            Metadata.Key.of("x-correlation-id", Metadata.ASCII_STRING_MARSHALLER);

    static final Context.Key<String> CORRELATION_ID = Context.key("correlationId");

    @Override
    public <Q, R> ServerCall.Listener<Q> interceptCall(ServerCall<Q, R> call, Metadata headers,
                                                       ServerCallHandler<Q, R> next) {
        String incoming = headers.get(HEADER);
        if (incoming == null || !RequestContextFilter.SAFE_CORRELATION_ID.matcher(incoming).matches()) {
            return next.startCall(call, headers);
        }
        return Contexts.interceptCall(Context.current().withValue(CORRELATION_ID, incoming), call, headers, next);
    }

    /** The caller's correlationId for the current gRPC call, or a new grpc-... id if it sent none (or an unsafe one). */
    public static String current() {
        String id = CORRELATION_ID.get();
        return id != null ? id : "grpc-" + UUID.randomUUID().toString().substring(0, 8);
    }
}
