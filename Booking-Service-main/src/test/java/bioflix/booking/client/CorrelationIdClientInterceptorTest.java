package bioflix.booking.client;

import bioflix.booking.service.BookingService;
import bioflix.catalog.grpc.CatalogServiceGrpc;
import bioflix.catalog.grpc.GetShowtimeRequest;
import bioflix.catalog.grpc.ShowtimeResponse;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.Server;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.ServerInterceptors;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/** The correlationId reaches the (fake, in-process) catalog server as gRPC metadata. */
class CorrelationIdClientInterceptorTest {

    private static final String SHOW = "66f000000000000000000c01";
    private static final String NONE = "<none>";

    private final AtomicReference<String> receivedByCatalog = new AtomicReference<>();

    private Server server;
    private ManagedChannel channel;
    private CatalogClient client;

    @BeforeEach
    void setUp() throws Exception {
        String name = InProcessServerBuilder.generateName();
        ServerInterceptor recordMetadata = new ServerInterceptor() {
            @Override
            public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(ServerCall<ReqT, RespT> call, Metadata headers,
                                                                         ServerCallHandler<ReqT, RespT> next) {
                String value = headers.get(CorrelationIdClientInterceptor.CORRELATION_ID);
                receivedByCatalog.set(value == null ? NONE : value);
                return next.startCall(call, headers);
            }
        };
        server = InProcessServerBuilder.forName(name)
                .addService(ServerInterceptors.intercept(new FakeCatalog(), recordMetadata))
                .build().start();
        channel = InProcessChannelBuilder.forName(name).build();
        client = new CatalogClient(CatalogServiceGrpc.newBlockingStub(channel), Duration.ofSeconds(2));
    }

    @AfterEach
    void tearDown() {
        MDC.clear();
        channel.shutdownNow();
        server.shutdownNow();
    }

    @Test
    void theCorrelationIdFromTheMdcIsSentToCatalog() {
        MDC.put(BookingService.CORRELATION_ID, "req-42");

        client.getShowtime(SHOW);

        assertThat(receivedByCatalog.get()).isEqualTo("req-42");
    }

    @Test
    void nothingIsSentWithoutACorrelationId() {
        client.getShowtime(SHOW);

        assertThat(receivedByCatalog.get()).isEqualTo(NONE);
    }

    private static class FakeCatalog extends CatalogServiceGrpc.CatalogServiceImplBase {
        @Override
        public void getShowtime(GetShowtimeRequest request, StreamObserver<ShowtimeResponse> observer) {
            observer.onNext(CatalogClientTest.showtime());
            observer.onCompleted();
        }
    }
}
