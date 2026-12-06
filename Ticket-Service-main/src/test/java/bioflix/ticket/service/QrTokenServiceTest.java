package bioflix.ticket.service;

import bioflix.ticket.exception.InvalidQrTokenException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

class QrTokenServiceTest {

    private static final String SECRET = "test-secret-test-secret-test-secret-0000";
    private final QrTokenService tokens = new QrTokenService(SECRET, JsonMapper.builder().build());

    @Test
    void signedTokenVerifiesAndCarriesClaims() {
        // Arrange
        String token = tokens.sign("TK-AAAA-BBBB", "66f000000000000000000c01");

        // Act
        QrTokenService.Claims claims = tokens.verify(token);

        // Assert
        assertThat(token).startsWith("eyJhbGciOiJIUzI1NiJ9.");
        assertThat(claims).isEqualTo(new QrTokenService.Claims("TK-AAAA-BBBB", "66f000000000000000000c01"));
    }

    @Test
    void tamperedPayloadIsRejected() {
        // Arrange
        String[] parts = tokens.sign("TK-AAAA-BBBB", "show-1").split("\\.");
        String forgedPayload = Base64.getUrlEncoder().withoutPadding().encodeToString(
                "{\"ticketNumber\":\"TK-ZZZZ-ZZZZ\",\"showtimeId\":\"show-1\"}".getBytes(StandardCharsets.UTF_8));
        String tampered = parts[0] + "." + forgedPayload + "." + parts[2];

        // Act
        Throwable thrown = catchThrowable(() -> tokens.verify(tampered));

        // Assert
        assertThat(thrown).isInstanceOf(InvalidQrTokenException.class);
    }

    @Test
    void tokenFromAnotherSecretIsRejected() {
        // Arrange
        QrTokenService other = new QrTokenService("another-secret-another-secret-111111", JsonMapper.builder().build());
        String token = other.sign("TK-AAAA-BBBB", "show-1");

        // Act
        Throwable thrown = catchThrowable(() -> tokens.verify(token));

        // Assert
        assertThat(thrown).isInstanceOf(InvalidQrTokenException.class);
    }

    @ParameterizedTest(name = "[{index}] \"{0}\" is rejected")
    @NullAndEmptySource
    @ValueSource(strings = {
            " ",                                   // only whitespace
            "TK-AAAA-BBBB",                        // the plain ticket number, no token
            "a.b.c",                               // three parts, but not ours
            "eyJhbGciOiJIUzI1NiJ9.e30",            // two parts – signature missing
            "eyJhbGciOiJIUzI1NiJ9.e30.c2ln.extra", // four parts
            "eyJhbGciOiJub25lIn0.e30.c2ln",        // header {"alg":"none"}
            "eyJhbGciOiJIUzI1NiJ9.e30.!!!"         // signature is not base64url
    })
    void malformedOrMissingTokenIsRejected(String token) {
        // Arrange – the token comes from the parameter

        // Act
        Throwable thrown = catchThrowable(() -> tokens.verify(token));

        // Assert
        assertThat(thrown).isInstanceOf(InvalidQrTokenException.class);
    }

    @Test
    void validTokenWithSurroundingWhitespaceIsAccepted() {
        // Arrange – a scanner may add a newline after what it read
        String token = " " + tokens.sign("TK-AAAA-BBBB", "show-1") + "\n";

        // Act
        QrTokenService.Claims claims = tokens.verify(token);

        // Assert
        assertThat(claims.ticketNumber()).isEqualTo("TK-AAAA-BBBB");
    }

    // ---------------------------------------------------------------- secret length: the limit is 32 bytes

    @ParameterizedTest(name = "secret of {0} bytes is refused")
    @ValueSource(ints = {0, 1, 31})
    void secretShorterThan32BytesIsRefused(int length) {
        // Arrange
        String secret = "s".repeat(length);

        // Act
        Throwable thrown = catchThrowable(() -> new QrTokenService(secret, JsonMapper.builder().build()));

        // Assert
        assertThat(thrown).isInstanceOf(IllegalStateException.class);
    }

    @ParameterizedTest(name = "secret of {0} bytes is accepted")
    @ValueSource(ints = {32, 33, 64})
    void secretOf32BytesOrMoreIsAccepted(int length) {
        // Arrange
        String secret = "s".repeat(length);

        // Act
        QrTokenService service = new QrTokenService(secret, JsonMapper.builder().build());

        // Assert
        assertThat(service.verify(service.sign("TK-AAAA-BBBB", "show-1")).ticketNumber()).isEqualTo("TK-AAAA-BBBB");
    }

    @Test
    void secretLengthIsCountedInBytesNotCharacters() {
        // Arrange – 16 characters, but "æ" is 2 bytes in UTF-8, so 32 bytes
        String secret = "æ".repeat(16);

        // Act
        Throwable thrown = catchThrowable(() -> new QrTokenService(secret, JsonMapper.builder().build()));

        // Assert
        assertThat(thrown).isNull();
    }
}
