package bioflix.gateway.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;

@Component
public class IdentityFilter implements GlobalFilter, Ordered {

    public static final String USER_ID = "X-User-Id";
    public static final String USER_ROLE = "X-User-Role";

    private static final Logger log = LoggerFactory.getLogger(IdentityFilter.class);

    private final UserServiceClient userService;

    public IdentityFilter(UserServiceClient userService) {
        this.userService = userService;
    }

    @Override
    public int getOrder() {
        return -100;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerWebExchange stripped = exchange.mutate()
                .request(r -> r.headers(h -> {
                    h.remove(USER_ID);
                    h.remove(USER_ROLE);
                }))
                .build();

        AuthMode mode = authMode(exchange);
        String authorization = exchange.getRequest().getHeaders().getFirst(HttpHeaders.AUTHORIZATION);
        boolean hasToken = authorization != null && !authorization.isBlank();

        if (mode == AuthMode.NONE || (mode == AuthMode.OPTIONAL && !hasToken)) {
            return chain.filter(stripped);
        }
        if (!hasToken) {
            return problem(exchange.getResponse(), HttpStatus.UNAUTHORIZED, "Missing Authorization header");
        }

        return userService.validate(authorization)
                .map(Validation::ok)
                .onErrorResume(ex -> Mono.just(Validation.failed(ex)))
                .flatMap(validation -> validation.identity() != null
                        ? chain.filter(withIdentity(stripped, validation.identity()))
                        : reject(exchange.getResponse(), validation.error()));
    }

    private static ServerWebExchange withIdentity(ServerWebExchange exchange, Identity identity) {
        return exchange.mutate()
                .request(r -> r.headers(h -> {
                    h.set(USER_ID, identity.userId().toString());
                    h.set(USER_ROLE, identity.role());
                }))
                .build();
    }

    private static Mono<Void> reject(ServerHttpResponse response, Throwable error) {
        if (error instanceof AccessDeniedException denied) {
            return passThrough(response, denied.status(), denied.body());
        }
        log.error("Could not validate token with user-service: {}", error.getMessage());
        return problem(response, HttpStatus.SERVICE_UNAVAILABLE, "Could not validate the token right now – try again");
    }

    private record Validation(Identity identity, Throwable error) {
        static Validation ok(Identity identity) {
            return new Validation(identity, null);
        }

        static Validation failed(Throwable error) {
            return new Validation(null, error);
        }
    }

    private static AuthMode authMode(ServerWebExchange exchange) {
        Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
        return route == null ? AuthMode.REQUIRED : AuthMode.from(route.getMetadata().get("auth"));
    }

    private static Mono<Void> passThrough(ServerHttpResponse response, HttpStatusCode status, String body) {
        if (body == null || body.isBlank()) {
            return problem(response, status, "Access denied");
        }
        return write(response, status, body);
    }

    private static Mono<Void> problem(ServerHttpResponse response, HttpStatusCode status, String detail) {
        String body = """
                {"type":"about:blank","title":"%s","status":%d,"detail":"%s"}"""
                .formatted(HttpStatus.valueOf(status.value()).getReasonPhrase(), status.value(),
                        detail.replace("\"", "'"));
        return write(response, status, body);
    }

    private static Mono<Void> write(ServerHttpResponse response, HttpStatusCode status, String body) {
        if (response.isCommitted()) {
            return Mono.empty();
        }
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_PROBLEM_JSON);
        DataBuffer buffer = response.bufferFactory().wrap(body.getBytes(StandardCharsets.UTF_8));
        return response.writeWith(Mono.just(buffer));
    }
}
