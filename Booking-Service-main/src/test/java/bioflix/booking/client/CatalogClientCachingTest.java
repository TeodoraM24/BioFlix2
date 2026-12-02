package bioflix.booking.client;

import bioflix.booking.exception.NotFoundException;
import bioflix.catalog.grpc.CatalogServiceGrpc;
import bioflix.catalog.grpc.GetShowtimeRequest;
import bioflix.catalog.grpc.ShowtimeResponse;
import io.grpc.ManagedChannel;
import io.grpc.Server;
import io.grpc.Status;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Checks @Cacheable("showtimes") with a real Spring cache proxy around CatalogClient and a fake Catalog gRPC
 * server in the same JVM (no network, no database). Many customers looking at the same seat map should
 * cause one gRPC call, not one each – but errors must never be cached.
 */
@SpringJUnitConfig(CatalogClientCachingTest.TestConfig.class)
class CatalogClientCachingTest {

    private static final String SHOW_1 = "66f000000000000000000c01";
    private static final String SHOW_2 = "66f000000000000000000c02";
    private static final String SERVER_NAME = InProcessServerBuilder.generateName();

    /** How many times the fake Catalog was really called, and an error it should answer with (null = OK). */
    static final AtomicInteger CALLS = new AtomicInteger();
    static final AtomicReference<Status> FAIL_WITH = new AtomicReference<>();

    /** @TestConfiguration is skipped by component scanning, so the @SpringBootTest tests never pick it up. */
    @TestConfiguration
    @EnableCaching
    static class TestConfig {
        @Bean(destroyMethod = "shutdownNow")
        Server fakeCatalogServer() throws IOException {
            return InProcessServerBuilder.forName(SERVER_NAME).addService(new FakeCatalog()).build().start();
        }

        @Bean(destroyMethod = "shutdownNow")
        ManagedChannel catalogChannel(Server fakeCatalogServer) {
            return InProcessChannelBuilder.forName(SERVER_NAME).build();
        }

        @Bean
        CacheManager cacheManager() {
            return new ConcurrentMapCacheManager("showtimes");
        }

        @Bean
        CatalogClient catalogClient(ManagedChannel catalogChannel) {
            return new CatalogClient(CatalogServiceGrpc.newBlockingStub(catalogChannel), Duration.ofSeconds(2));
        }
    }

    @Autowired CatalogClient client;
    @Autowired CacheManager cacheManager;

    @BeforeEach
    void reset() {
        CALLS.set(0);
        FAIL_WITH.set(null);
        cacheManager.getCache("showtimes").clear();
    }

    @Test
    void sameShowtimeIsFetchedFromCatalogOnlyOnce() {
        ShowtimeInfo first = client.getShowtime(SHOW_1);
        ShowtimeInfo second = client.getShowtime(SHOW_1);
        ShowtimeInfo third = client.getShowtime(SHOW_1);

        assertThat(CALLS.get()).isEqualTo(1);
        assertThat(second).isSameAs(first);
        assertThat(third.movieTitle()).isEqualTo("Dune: Part Two");
    }

    @Test
    void eachShowtimeHasItsOwnCacheEntry() {
        assertThat(client.getShowtime(SHOW_1).showtimeId()).isEqualTo(SHOW_1);
        assertThat(client.getShowtime(SHOW_2).showtimeId()).isEqualTo(SHOW_2);
        client.getShowtime(SHOW_2);

        assertThat(CALLS.get()).isEqualTo(2);
    }

    @Test
    void errorsAreNotCached() {
        FAIL_WITH.set(Status.NOT_FOUND);
        assertThatThrownBy(() -> client.getShowtime(SHOW_1)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> client.getShowtime(SHOW_1)).isInstanceOf(NotFoundException.class);
        assertThat(CALLS.get()).isEqualTo(2);

        // once Catalog knows the showtime, the next call goes through and is cached from then on
        FAIL_WITH.set(null);
        client.getShowtime(SHOW_1);
        client.getShowtime(SHOW_1);
        assertThat(CALLS.get()).isEqualTo(3);
    }

    @Test
    void evictingTheCacheFetchesAgain() {
        client.getShowtime(SHOW_1);
        cacheManager.getCache("showtimes").evict(SHOW_1);
        client.getShowtime(SHOW_1);

        assertThat(CALLS.get()).isEqualTo(2);
    }

    private static class FakeCatalog extends CatalogServiceGrpc.CatalogServiceImplBase {
        @Override
        public void getShowtime(GetShowtimeRequest request, StreamObserver<ShowtimeResponse> observer) {
            CALLS.incrementAndGet();
            Status error = FAIL_WITH.get();
            if (error != null) {
                observer.onError(error.asRuntimeException());
                return;
            }
            observer.onNext(CatalogClientTest.showtime().toBuilder().setShowtimeId(request.getShowtimeId()).build());
            observer.onCompleted();
        }
    }
}
