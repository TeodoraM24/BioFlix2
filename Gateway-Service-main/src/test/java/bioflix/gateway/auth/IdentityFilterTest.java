package bioflix.gateway.auth;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.ConnectException;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class IdentityFilterTest {

    private static final UUID ANNA = UUID.fromString("a91e44f0-1111-4c55-9a43-5d1b7f0e9a21");

    private UserServiceClient userService;
    private IdentityFilter filter;
    private AtomicReference<ServerWebExchange> forwarded;
    private GatewayFilterChain chain;

    @BeforeEach
    void setUp() {
        userService = mock(UserServiceClient.class);
        filter = new IdentityFilter(userService);
        forwarded = new AtomicReference<>();
        chain = exchange -> {
            forwarded.set(exchange);
            return Mono.empty();
        };
    }

    @Test
    void validTokenReplacesSpoofedHeadersWithTheRealIdentity() {
        when(userService.validate("Bearer good")).thenReturn(Mono.just(new Identity(ANNA, "CUSTOMER")));
        MockServerWebExchange exchange = exchange("required", MockServerHttpRequest.get("/api/bookings/me")
                .header("Authorization", "Bearer good")
                .header(IdentityFilter.USER_ID, UUID.randomUUID().toString())
                .header(IdentityFilter.USER_ROLE, "ADMIN"));

        filter.filter(exchange, chain).block();

        assertThat(forwarded.get().getRequest().getHeaders().get(IdentityFilter.USER_ID)).containsExactly(ANNA.toString());
        assertThat(forwarded.get().getRequest().getHeaders().get(IdentityFilter.USER_ROLE)).containsExactly("CUSTOMER");
    }

    @Test
    void missingTokenOnProtectedRouteIs401AndNotForwarded() {
        MockServerWebExchange exchange = exchange("required", MockServerHttpRequest.get("/api/bookings/me")
                .header(IdentityFilter.USER_ROLE, "ADMIN"));

        filter.filter(exchange, chain).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(forwarded.get()).isNull();
        verifyNoInteractions(userService);
    }

    @Test
    void rejectionFromUserServiceIsPassedOn() {
        when(userService.validate(anyString())).thenReturn(Mono.error(new AccessDeniedException(HttpStatus.FORBIDDEN,
                "{\"detail\":\"This account has been deleted\"}")));
        MockServerWebExchange exchange = exchange("required", MockServerHttpRequest.get("/api/tickets")
                .header("Authorization", "Bearer deleted"));

        filter.filter(exchange, chain).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(exchange.getResponse().getBodyAsString().block()).contains("This account has been deleted");
        assertThat(forwarded.get()).isNull();
    }

    @Test
    void userServiceDownIs503AndNeverLetsTheRequestThrough() {
        when(userService.validate(anyString())).thenReturn(Mono.error(new ConnectException("Connection refused")));
        MockServerWebExchange exchange = exchange("required", MockServerHttpRequest.get("/api/payments/mine")
                .header("Authorization", "Bearer good"));

        filter.filter(exchange, chain).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(forwarded.get()).isNull();
    }

    @Test
    void optionalRouteWithoutTokenIsForwardedWithoutIdentity() {
        MockServerWebExchange exchange = exchange("optional", MockServerHttpRequest.get("/api/v1/movies")
                .header(IdentityFilter.USER_ID, UUID.randomUUID().toString())
                .header(IdentityFilter.USER_ROLE, "ADMIN"));

        filter.filter(exchange, chain).block();

        assertThat(forwarded.get().getRequest().getHeaders().containsHeader(IdentityFilter.USER_ID)).isFalse();
        assertThat(forwarded.get().getRequest().getHeaders().containsHeader(IdentityFilter.USER_ROLE)).isFalse();
        verifyNoInteractions(userService);
    }

    @Test
    void optionalRouteWithTokenGetsTheIdentity() {
        when(userService.validate("Bearer admin")).thenReturn(Mono.just(new Identity(ANNA, "ADMIN")));
        MockServerWebExchange exchange = exchange("optional", MockServerHttpRequest.get("/api/v1/movies")
                .header("Authorization", "Bearer admin"));

        filter.filter(exchange, chain).block();

        assertThat(forwarded.get().getRequest().getHeaders().getFirst(IdentityFilter.USER_ROLE)).isEqualTo("ADMIN");
    }

    @Test
    void publicRouteIsForwardedUntouchedExceptForTheStrippedHeaders() {
        MockServerWebExchange exchange = exchange("none", MockServerHttpRequest.post("/api/payments/webhook/stripe")
                .header("Stripe-Signature", "t=1,v1=abc")
                .header(IdentityFilter.USER_ROLE, "ADMIN"));

        filter.filter(exchange, chain).block();

        assertThat(forwarded.get().getRequest().getHeaders().getFirst("Stripe-Signature")).isEqualTo("t=1,v1=abc");
        assertThat(forwarded.get().getRequest().getHeaders().containsHeader(IdentityFilter.USER_ROLE)).isFalse();
        verifyNoInteractions(userService);
    }

    @Test
    void routeWithoutAuthMetadataDefaultsToRequired() {
        MockServerWebExchange exchange = exchange(null, MockServerHttpRequest.get("/api/something"));

        filter.filter(exchange, chain).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    private static MockServerWebExchange exchange(String auth, MockServerHttpRequest.BaseBuilder<?> request) {
        MockServerWebExchange exchange = MockServerWebExchange.from(request);
        Route.AsyncBuilder route = Route.async().id("test").uri("http://backend").predicate(e -> true);
        if (auth != null) {
            route.metadata("auth", auth);
        }
        exchange.getAttributes().put(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR, route.build());
        return exchange;
    }
}
