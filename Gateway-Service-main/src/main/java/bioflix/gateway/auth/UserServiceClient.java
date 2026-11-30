package bioflix.gateway.auth;

import io.netty.channel.ChannelOption;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClient;

import java.time.Duration;

@Component
public class UserServiceClient {

    private final WebClient client;

    public UserServiceClient(@Value("${app.user-service.url}") String baseUrl,
                             @Value("${app.user-service.timeout:3s}") Duration timeout) {
        HttpClient httpClient = HttpClient.create()
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, (int) timeout.toMillis())
                .responseTimeout(timeout);
        this.client = WebClient.builder()
                .baseUrl(baseUrl)
                .clientConnector(new ReactorClientHttpConnector(httpClient))
                .build();
    }

    public Mono<Identity> validate(String authorization) {
        return client.get()
                .uri("/api/v1/auth/validate")
                .header(HttpHeaders.AUTHORIZATION, authorization)
                .exchangeToMono(response -> {
                    if (response.statusCode().is2xxSuccessful()) {
                        return response.bodyToMono(Identity.class);
                    }
                    if (response.statusCode().is4xxClientError()) {
                        return response.bodyToMono(String.class)
                                .defaultIfEmpty("")
                                .flatMap(body -> Mono.error(new AccessDeniedException(response.statusCode(), body)));
                    }
                    return response.releaseBody()
                            .then(Mono.error(new IllegalStateException(
                                    "user-service answered " + response.statusCode().value())));
                })
                .filter(identity -> identity.userId() != null && identity.role() != null)
                .switchIfEmpty(Mono.error(new IllegalStateException("user-service returned no userId/role")));
    }
}
