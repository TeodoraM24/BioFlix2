package bioflix.catalog.services;

import bioflix.catalog.dto.HallRequest;
import bioflix.catalog.dto.MovieRequest;
import bioflix.catalog.dto.ShowtimeRequest;
import bioflix.catalog.entity.AgeRating;
import bioflix.catalog.entity.MovieStatus;
import bioflix.catalog.entity.SeatType;
import bioflix.catalog.entity.ShowFormat;
import bioflix.catalog.service.Ids;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Unit tests of the request limits (Bean Validation, answered with 400) and of the id check (404). */
class RequestValidationTest {

    private static jakarta.validation.ValidatorFactory factory;
    private static Validator validator;

    @BeforeAll
    static void setUp() {
        factory = Validation.buildDefaultValidatorFactory();
        validator = factory.getValidator();
    }

    @AfterAll
    static void tearDown() {
        factory.close();
    }

    private static MovieRequest movie(String title, String posterUrl, List<String> genres) {
        return new MovieRequest(title, "neon-harbor", "Demo", 120, AgeRating.AGE_15, genres, "en",
                LocalDate.of(2026, 12, 1), posterUrl, MovieStatus.NOW_SHOWING);
    }

    private static Set<String> invalidFields(Object request) {
        Set<ConstraintViolation<Object>> violations = validator.validate(request);
        return violations.stream().map(v -> v.getPropertyPath().toString()).collect(java.util.stream.Collectors.toSet());
    }

    // ------------------------------------------------------------------ movie

    @Test
    @DisplayName("A normal movie request is valid")
    void movie_valid() {
        assertTrue(invalidFields(movie("Neon Harbor", "https://example.com/p.jpg", List.of("Action"))).isEmpty());
        assertTrue(invalidFields(movie("Neon Harbor", null, null)).isEmpty());   // optional fields may be left out
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://example.com/p.jpg", "javascript:alert(1)", "data:image/png;base64,AAAA",
            "https://exa mple.com/p.jpg", "example.com/p.jpg"})
    @DisplayName("posterUrl must be an https:// URL (no javascript:, data: or plain http)")
    void movie_posterUrlNotHttps_invalid(String url) {
        assertEquals(Set.of("posterUrl"), invalidFields(movie("Neon Harbor", url, null)));
    }

    @Test
    @DisplayName("A title with a line break is invalid, so it cannot forge a log line")
    void movie_titleWithLineBreak_invalid() {
        assertEquals(Set.of("title"), invalidFields(movie("Neon\nINFO fake log line", null, null)));
    }

    @Test
    @DisplayName("A title over 200 characters and more than 10 genres are invalid")
    void movie_tooLong_invalid() {
        String longTitle = "x".repeat(201);
        List<String> genres = IntStream.range(0, 11).mapToObj(i -> "Genre" + i).toList();

        assertEquals(Set.of("title", "genres"), invalidFields(movie(longTitle, null, genres)));
    }

    // ------------------------------------------------------------------ hall

    private static HallRequest hall(int rows, int seatsPerRow) {
        List<HallRequest.RowDto> rowList = IntStream.range(0, rows)
                .mapToObj(r -> new HallRequest.RowDto("A",
                        IntStream.rangeClosed(1, seatsPerRow)
                                .mapToObj(n -> new HallRequest.SeatDto(n, SeatType.STANDARD)).toList()))
                .toList();
        return new HallRequest("Sal 1", "Bioflix Nørreport", "København", rowList);
    }

    @Test
    @DisplayName("A hall of 50 rows x 100 seats is the largest allowed")
    void hall_largest_valid() {
        assertTrue(invalidFields(hall(50, 100)).isEmpty());
    }

    @Test
    @DisplayName("More than 50 rows or more than 100 seats in a row is invalid")
    void hall_tooBig_invalid() {
        assertEquals(Set.of("rows"), invalidFields(hall(51, 1)));
        assertEquals(Set.of("rows[0].seats"), invalidFields(hall(1, 101)));
    }

    @Test
    @DisplayName("A null row in the list is invalid instead of crashing the mapper")
    void hall_nullRow_invalid() {
        HallRequest request = new HallRequest("Sal 1", "Bioflix", "København", Collections.singletonList(null));
        assertFalse(invalidFields(request).isEmpty());
    }

    // ------------------------------------------------------------------ showtime

    private static ShowtimeRequest showtime(int price) {
        return new ShowtimeRequest("m1", "h1", Instant.now().plus(1, ChronoUnit.DAYS), ShowFormat.TWO_D,
                "en", "da", Map.of(SeatType.STANDARD, price));
    }

    @Test
    @DisplayName("A seat price above 10,000 kr (1,000,000 øre) is invalid")
    void showtime_priceTooHigh_invalid() {
        assertTrue(invalidFields(showtime(1_000_000)).isEmpty());
        assertFalse(invalidFields(showtime(1_000_001)).isEmpty());
    }

    // ------------------------------------------------------------------ ids

    @ParameterizedTest
    @ValueSource(strings = {"6b138397ab6d27f70fa14655", "m1", "neon-harbor", "abc_123"})
    @DisplayName("Ids and slugs made of letters, digits, - and _ are accepted")
    void ids_safe(String id) {
        assertTrue(Ids.isSafe(id));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "bad id", "abc\nINFO fake", "abc\r", "../etc", "{\"$ne\":null}"})
    @DisplayName("Ids with spaces, line breaks or other characters are refused")
    void ids_unsafe(String id) {
        assertFalse(Ids.isSafe(id));
    }

    @Test
    @DisplayName("An id longer than 64 characters is refused")
    void ids_tooLong() {
        assertFalse(Ids.isSafe("a".repeat(65)));
    }
}
