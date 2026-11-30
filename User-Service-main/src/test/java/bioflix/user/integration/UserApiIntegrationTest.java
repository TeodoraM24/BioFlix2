package bioflix.user.integration;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@ActiveProfiles("dev")
@TestPropertySource(properties = {
        "app.admin-emails=admin@test.local",
        "app.outbox.poll-interval=200",
        "management.prometheus.metrics.export.enabled=true"
})
class UserApiIntegrationTest {

    private static final String EVENTS_QUEUE = "test.user-events";
    private static final String EMAIL_CLAIM = "https://cinema.local/email";
    private static final String NAME_CLAIM = "https://cinema.local/name";
    private static final Duration WAIT = Duration.ofSeconds(15);

    @Container @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    @Container @ServiceConnection
    static RabbitMQContainer rabbit = new RabbitMQContainer("rabbitmq:4-management-alpine");

    @Autowired MockMvc mvc;
    @Autowired JwtEncoder jwtEncoder;
    @Autowired JsonMapper jsonMapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired AmqpAdmin amqpAdmin;
    @Autowired RabbitTemplate rabbitTemplate;
    @Autowired TopicExchange cinemaEventsExchange;

    @BeforeEach
    void setUp() {
        Queue queue = new Queue(EVENTS_QUEUE, true, false, false);
        amqpAdmin.declareQueue(queue);
        amqpAdmin.declareBinding(BindingBuilder.bind(queue).to(cinemaEventsExchange).with("user.#"));
        amqpAdmin.purgeQueue(EVENTS_QUEUE, false);
    }

    // ---------------------------------------------------------------- authentication

    @Test
    void requestWithoutTokenIsUnauthorized() throws Exception {
        mvc.perform(get("/api/v1/users/me")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/auth/validate")).andExpect(status().isUnauthorized());
    }

    @Test
    void tokenSignedWithAnotherKeyIsUnauthorized() throws Exception {
        JwtEncoder attacker = new NimbusJwtEncoder(new ImmutableSecret<>(new SecretKeySpec(
                "an-attacker-who-guessed-wrong-0123456789".getBytes(StandardCharsets.UTF_8), "HmacSHA256")));
        String forged = encode(attacker, claims("auth0|eve", "admin@test.local", "Eve", Instant.now().plusSeconds(600)));

        mvc.perform(get("/api/v1/users/me").header("Authorization", "Bearer " + forged))
                .andExpect(status().isUnauthorized());
        assertThat(userCount("auth0|eve")).isZero();
    }

    @Test
    void expiredTokenIsUnauthorized() throws Exception {
        String expired = encode(jwtEncoder, claims("auth0|late", "late@example.com", "Late", Instant.now().minusSeconds(120)));

        mvc.perform(get("/api/v1/users/me").header("Authorization", "Bearer " + expired))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void tokenWithoutEmailClaimIsUnauthorized() throws Exception {
        mvc.perform(get("/api/v1/users/me").header("Authorization", "Bearer " + token("auth0|" + UUID.randomUUID(), null, "No Mail")))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void devTokenEndpointIssuesAWorkingToken() throws Exception {
        String sub = "auth0|" + UUID.randomUUID();
        String body = mvc.perform(post("/api/v1/dev/token").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"sub":"%s","email":"%s@example.com","name":"Dev User"}
                                """.formatted(sub, sub.substring(6))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String token = jsonMapper.readTree(body).get("access_token").asString();

        mvc.perform(get("/api/v1/users/me").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fullName").value("Dev User"));
    }

    // ---------------------------------------------------------------- first login: database + outbox + RabbitMQ

    @Test
    void firstLoginStoresUserAndPublishesUserRegistered() throws Exception {
        TestUser anna = newUser("Anna Hansen");

        JsonNode me = json(mvc.perform(get("/api/v1/users/me").header("Authorization", anna.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value(anna.email()))
                .andExpect(jsonPath("$.role").value("CUSTOMER")));
        String userId = me.get("id").asString();

        assertThat(userCount(anna.sub())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE aggregate_id = ?::uuid "
                + "AND event_type = 'user.registered'", Integer.class, userId)).isEqualTo(1);

        Message message = awaitEvent("user.registered", userId);
        JsonNode envelope = jsonMapper.readTree(message.getBody());
        assertThat(message.getMessageProperties().getMessageId()).isEqualTo(envelope.get("eventId").asString());
        assertThat(message.getMessageProperties().getReceivedRoutingKey()).isEqualTo("user.registered");
        assertThat(envelope.get("version").asInt()).isEqualTo(1);
        assertThat(envelope.get("producer").asString()).isEqualTo("user-service");
        assertThat(envelope.get("data").get("email").asString()).isEqualTo(anna.email());
        assertThat(envelope.get("data").get("fullName").asString()).isEqualTo("Anna Hansen");

        await().atMost(WAIT).untilAsserted(() -> assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM outbox_events WHERE aggregate_id = ?::uuid AND published_at IS NOT NULL",
                Integer.class, userId)).isEqualTo(1));
    }

    @Test
    void secondLoginDoesNotCreateAnotherUserOrEvent() throws Exception {
        TestUser anna = newUser("Anna");
        String userId = loginAndGetId(anna);
        mvc.perform(get("/api/v1/users/me").header("Authorization", anna.bearer())).andExpect(status().isOk());

        assertThat(userCount(anna.sub())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE aggregate_id = ?::uuid",
                Integer.class, userId)).isEqualTo(1);
    }

    @Test
    void validateReturnsOurUserIdAndRole() throws Exception {
        TestUser anna = newUser("Anna");
        String userId = loginAndGetId(anna);

        mvc.perform(get("/api/v1/auth/validate").header("Authorization", anna.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value(userId))
                .andExpect(jsonPath("$.role").value("CUSTOMER"))
                .andExpect(jsonPath("$.auth0Sub").value(anna.sub()));
    }

    // ---------------------------------------------------------------- profile changes

    @Test
    void profileUpdatePublishesUserUpdated() throws Exception {
        TestUser anna = newUser("Anna");
        String userId = loginAndGetId(anna);
        String newEmail = "new-" + anna.email();

        mvc.perform(put("/api/v1/users/me").header("Authorization", anna.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","fullName":"Anna Hansen","phone":"+45 12345678","smsOptIn":true}
                                """.formatted(newEmail)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value(newEmail))
                .andExpect(jsonPath("$.smsOptIn").value(true));

        JsonNode data = jsonMapper.readTree(awaitEvent("user.updated", userId).getBody()).get("data");
        assertThat(data.get("email").asString()).isEqualTo(newEmail);
        assertThat(data.get("phone").asString()).isEqualTo("+45 12345678");
        assertThat(data.get("smsOptIn").asBoolean()).isTrue();
    }

    @Test
    void invalidProfileUpdateIsBadRequest() throws Exception {
        TestUser anna = newUser("Anna");

        mvc.perform(put("/api/v1/users/me").header("Authorization", anna.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"not-an-email","fullName":"Anna"}
                                """))
                .andExpect(status().isBadRequest());
        mvc.perform(put("/api/v1/users/me").header("Authorization", anna.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","fullName":"Anna","smsOptIn":true}
                                """.formatted(anna.email())))
                .andExpect(status().isBadRequest());
    }

    @Test
    void takingAnotherUsersEmailIsAConflict() throws Exception {
        TestUser anna = newUser("Anna");
        TestUser bob = newUser("Bob");
        loginAndGetId(anna);
        loginAndGetId(bob);

        mvc.perform(put("/api/v1/users/me").header("Authorization", bob.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","fullName":"Bob"}
                                """.formatted(anna.email().toUpperCase())))
                .andExpect(status().isConflict());
    }

    // ---------------------------------------------------------------- authorisation

    @Test
    void customerCannotUseAdminEndpoints() throws Exception {
        TestUser anna = newUser("Anna");
        TestUser bob = newUser("Bob");
        String annaId = loginAndGetId(anna);
        String bobId = loginAndGetId(bob);

        mvc.perform(get("/api/v1/users").header("Authorization", anna.bearer())).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/users/" + bobId).header("Authorization", anna.bearer())).andExpect(status().isForbidden());
        mvc.perform(put("/api/v1/users/" + annaId + "/role").header("Authorization", anna.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"ADMIN\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/api/v1/users/" + bobId).header("Authorization", anna.bearer())).andExpect(status().isForbidden());

        mvc.perform(get("/api/v1/users/" + annaId).header("Authorization", anna.bearer())).andExpect(status().isOk());
    }

    @Test
    void adminCanListUsersAndChangeRoles() throws Exception {
        TestUser admin = new TestUser("auth0|admin-" + UUID.randomUUID(), "admin@test.local", token(
                "auth0|admin-" + UUID.randomUUID(), "admin@test.local", "Admin"));
        jdbc.update("DELETE FROM users WHERE lower(email) = 'admin@test.local'");
        String adminId = loginAndGetId(admin);
        TestUser anna = newUser("Anna");
        String annaId = loginAndGetId(anna);

        mvc.perform(get("/api/v1/auth/validate").header("Authorization", admin.bearer()))
                .andExpect(jsonPath("$.role").value("ADMIN"));
        mvc.perform(get("/api/v1/users").header("Authorization", admin.bearer())).andExpect(status().isOk());
        mvc.perform(put("/api/v1/users/" + annaId + "/role").header("Authorization", admin.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"ADMIN\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("ADMIN"));
        mvc.perform(put("/api/v1/users/" + adminId + "/role").header("Authorization", admin.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"CUSTOMER\"}"))
                .andExpect(status().isForbidden());
    }

    // ---------------------------------------------------------------- delete (tombstone)

    @Test
    void deletedUserIsAnonymisedLockedOutAndPublishedAsTombstone() throws Exception {
        TestUser anna = newUser("Anna");
        String userId = loginAndGetId(anna);

        mvc.perform(delete("/api/v1/users/me").header("Authorization", anna.bearer())).andExpect(status().isNoContent());

        mvc.perform(get("/api/v1/users/me").header("Authorization", anna.bearer())).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/auth/validate").header("Authorization", anna.bearer())).andExpect(status().isForbidden());
        assertThat(jdbc.queryForObject("SELECT email FROM users WHERE id = ?::uuid", String.class, userId))
                .isEqualTo("deleted-" + userId + "@deleted.invalid");

        JsonNode data = jsonMapper.readTree(awaitEvent("user.deleted", userId).getBody()).get("data");
        assertThat(data.get("userId").asString()).isEqualTo(userId);
        assertThat(data.has("email")).isFalse();
        assertThat(data.has("fullName")).isFalse();
    }

    @Test
    void emailOfDeletedUserCanBeUsedAgain() throws Exception {
        TestUser anna = newUser("Anna");
        loginAndGetId(anna);
        mvc.perform(delete("/api/v1/users/me").header("Authorization", anna.bearer())).andExpect(status().isNoContent());

        TestUser newAnna = new TestUser("auth0|" + UUID.randomUUID(), anna.email(), null);
        newAnna = new TestUser(newAnna.sub(), newAnna.email(), token(newAnna.sub(), newAnna.email(), "Anna Again"));

        mvc.perform(get("/api/v1/users/me").header("Authorization", newAnna.bearer())).andExpect(status().isOk());
    }

    // ---------------------------------------------------------------- versioning and documentation

    @Test
    void unversionedPathIsGone() throws Exception {
        TestUser anna = newUser("Anna");

        mvc.perform(get("/api/users/me").header("Authorization", anna.bearer())).andExpect(status().isNotFound());
    }

    @Test
    void openApiDocumentIsPublicAndDescribesTheV1Endpoints() throws Exception {
        mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.info.version").value("v1"))
                .andExpect(jsonPath("$.paths['/api/v1/users/me']").exists())
                .andExpect(jsonPath("$.paths['/api/v1/auth/validate']").exists())
                .andExpect(jsonPath("$.components.securitySchemes.bearer.scheme").value("bearer"));
    }

    @Test
    void schemaIsCreatedByFlyway() {
        assertThat(jdbc.queryForObject("SELECT max(version) FROM flyway_schema_history WHERE success",
                String.class)).isEqualTo("1");
    }

    // ---------------------------------------------------------------- monitoring

    @Test
    void prometheusMetricsArePublicInsideTheClusterAndCountPublishedEvents() throws Exception {
        TestUser anna = newUser("Anna");
        String userId = loginAndGetId(anna);
        awaitEvent("user.registered", userId);

        await().atMost(WAIT).untilAsserted(() -> assertThat(mvc.perform(get("/actuator/prometheus"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString())
                .contains("bioflix_outbox_pending{application=\"user-service\"}")
                .containsPattern("bioflix_outbox_published_total\\{[^}]*type=\"user.registered\"[^}]*} [1-9]")
                .contains("http_server_requests_seconds_count"));
        mvc.perform(get("/actuator/health/readiness")).andExpect(status().isOk());
        mvc.perform(get("/actuator/health/liveness")).andExpect(status().isOk());
    }

    // ---------------------------------------------------------------- helpers

    private record TestUser(String sub, String email, String token) {
        String bearer() {
            return "Bearer " + token;
        }
    }

    private TestUser newUser(String name) {
        String sub = "auth0|" + UUID.randomUUID();
        String email = sub.substring(6, 14) + "@example.com";
        return new TestUser(sub, email, token(sub, email, name));
    }

    private String loginAndGetId(TestUser user) throws Exception {
        return json(mvc.perform(get("/api/v1/users/me").header("Authorization", user.bearer()))
                .andExpect(status().isOk())).get("id").asString();
    }

    private JsonNode json(org.springframework.test.web.servlet.ResultActions result) throws Exception {
        return jsonMapper.readTree(result.andReturn().getResponse().getContentAsString());
    }

    private String token(String sub, String email, String name) {
        return encode(jwtEncoder, claims(sub, email, name, Instant.now().plusSeconds(600)));
    }

    private static JwtClaimsSet claims(String sub, String email, String name, Instant expiresAt) {
        JwtClaimsSet.Builder claims = JwtClaimsSet.builder()
                .issuer("bioflix-dev")
                .subject(sub)
                .issuedAt(expiresAt.minusSeconds(900))
                .expiresAt(expiresAt);
        if (email != null) {
            claims.claim(EMAIL_CLAIM, email);
        }
        if (name != null) {
            claims.claim(NAME_CLAIM, name);
        }
        return claims.build();
    }

    private static String encode(JwtEncoder encoder, JwtClaimsSet claims) {
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
    }

    private int userCount(String sub) {
        return jdbc.queryForObject("SELECT count(*) FROM users WHERE auth0_sub = ?", Integer.class, sub);
    }

    private Message awaitEvent(String type, String userId) {
        Message[] found = new Message[1];
        await().atMost(WAIT).until(() -> {
            Message message = rabbitTemplate.receive(EVENTS_QUEUE, 500);
            if (message == null) {
                return false;
            }
            JsonNode envelope = jsonMapper.readTree(message.getBody());
            if (type.equals(envelope.get("type").asString())
                    && userId.equals(envelope.get("data").get("userId").asString())) {
                found[0] = message;
                return true;
            }
            return false;
        });
        return found[0];
    }
}
