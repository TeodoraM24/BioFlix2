package bioflix.catalog.services;

import bioflix.catalog.dto.ShowtimeDetails;
import bioflix.catalog.dto.ShowtimeRequest;
import bioflix.catalog.dto.ShowtimeResponse;
import bioflix.catalog.entity.AgeRating;
import bioflix.catalog.entity.Hall;
import bioflix.catalog.entity.Movie;
import bioflix.catalog.entity.MovieStatus;
import bioflix.catalog.entity.SeatType;
import bioflix.catalog.entity.ShowFormat;
import bioflix.catalog.entity.Showtime;
import bioflix.catalog.entity.ShowtimeStatus;
import bioflix.catalog.exception.BusinessRuleException;
import bioflix.catalog.exception.ConflictException;
import bioflix.catalog.exception.NotFoundException;
import bioflix.catalog.mapper.CatalogMapper;
import bioflix.catalog.repository.HallRepository;
import bioflix.catalog.repository.MovieRepository;
import bioflix.catalog.repository.ShowtimeRepository;
import bioflix.catalog.service.CatalogValidation;
import bioflix.catalog.service.HallService;
import bioflix.catalog.service.MovieService;
import bioflix.catalog.service.ShowtimeService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit tests of ShowtimeService. The three repositories are mocked; MovieService, HallService,
 * the mapper and the validation are the real ones, so the tests cover how the services work together.
 */
@ExtendWith(MockitoExtension.class)
class ShowtimeServiceTest {

    @Mock MovieRepository movies;
    @Mock HallRepository halls;
    @Mock ShowtimeRepository showtimes;

    private ShowtimeService service;

    private final Instant start = Instant.now().plus(Duration.ofDays(1));
    /** Movie lasts 120 minutes, plus 25 minutes of ads. */
    private final Instant expectedEnd = start.plus(Duration.ofMinutes(145));

    @BeforeEach
    void setUp() {
        CatalogMapper mapper = new CatalogMapper();
        CatalogValidation validation = new CatalogValidation();
        MovieService movieService = new MovieService(movies, mapper, validation, showtimes);
        HallService hallService = new HallService(halls, mapper, validation);
        service = new ShowtimeService(showtimes, movieService, hallService, mapper, validation);
    }

    private static Movie movie() {
        return Movie.builder().id("m1").title("Neon Harbor").slug("neon-harbor").durationMinutes(120)
                .ageRating(AgeRating.AGE_15).status(MovieStatus.NOW_SHOWING).build();
    }

    /** A hall with one standard seat and one VIP seat, so prices for both are required. */
    private static Hall hall() {
        return Hall.builder().id("h1").name("Sal 1").capacity(2)
                .cinema(new Hall.CinemaInfo("Bioflix Nørreport", "København"))
                .rows(List.of(new Hall.SeatRow("A", List.of(
                        new Hall.Seat(1, SeatType.STANDARD),
                        new Hall.Seat(2, SeatType.VIP)))))
                .build();
    }

    private ShowtimeRequest request(Map<SeatType, Integer> prices) {
        return new ShowtimeRequest("m1", "h1", start, ShowFormat.TWO_D, "en", "da", prices);
    }

    private static final Map<SeatType, Integer> ALL_PRICES =
            Map.of(SeatType.STANDARD, 13500, SeatType.VIP, 17500);

    private Showtime existing(ShowtimeStatus status) {
        return Showtime.builder().id("s1").movieId("m1").hallId("h1")
                .startsAt(start).endsAt(expectedEnd).format(ShowFormat.TWO_D)
                .language("en").subtitles("da").prices(ALL_PRICES).currency("DKK")
                .status(status).build();
    }

    // ----------------------------------------------------------------- create

    @Test
    @DisplayName("listing the showtimes of a deleted movie (tombstone) is 404, like reading the movie itself")
    void listForMovie_deletedMovie_notFound() {
        Movie deleted = movie();
        deleted.setDeletedAt(Instant.now().minus(Duration.ofDays(1)));
        when(movies.findById("m1")).thenReturn(Optional.of(deleted));

        assertThrows(NotFoundException.class, () -> service.listForMovie("m1"));
        verifyNoInteractions(showtimes);
    }

    @Test
    @DisplayName("create for a deleted movie (tombstone) is 404 and nothing is saved")
    void create_deletedMovie_notFound() {
        Movie deleted = movie();
        deleted.setDeletedAt(Instant.now().minus(Duration.ofDays(1)));
        when(movies.findById("m1")).thenReturn(Optional.of(deleted));

        ShowtimeRequest body = request(ALL_PRICES);
        assertThrows(NotFoundException.class, () -> service.create(body));
        verify(showtimes, never()).save(any(Showtime.class));
    }

    @Test
    @DisplayName("create schedules the showtime: ends after duration + ads, DKK, status SCHEDULED")
    void create_valid_schedules() {
        when(movies.findById("m1")).thenReturn(Optional.of(movie()));
        when(halls.findById("h1")).thenReturn(Optional.of(hall()));
        when(showtimes.findOverlapping("h1", start, expectedEnd)).thenReturn(List.of());
        when(showtimes.save(any(Showtime.class))).thenAnswer(i -> {
            Showtime s = i.getArgument(0);
            s.setId("s1");
            return s;
        });

        ShowtimeResponse response = service.create(request(ALL_PRICES));

        assertEquals("s1", response.id());
        assertEquals(expectedEnd, response.endsAt());
        assertEquals(ShowtimeStatus.SCHEDULED, response.status());
        assertEquals("DKK", response.currency());
        assertEquals("Neon Harbor", response.movieTitle());
        assertEquals("Sal 1", response.hallName());
    }

    @Test
    @DisplayName("create in a hall that is already booked at that time is a conflict and nothing is saved")
    void create_overlap_conflict() {
        when(movies.findById("m1")).thenReturn(Optional.of(movie()));
        when(halls.findById("h1")).thenReturn(Optional.of(hall()));
        when(showtimes.findOverlapping("h1", start, expectedEnd))
                .thenReturn(List.of(existing(ShowtimeStatus.SCHEDULED)));

        ShowtimeRequest body = request(ALL_PRICES);
        assertThrows(ConflictException.class, () -> service.create(body));
        verify(showtimes, never()).save(any(Showtime.class));
    }

    @Test
    @DisplayName("create without a price for every seat type in the hall breaks a business rule")
    void create_missingPrice_businessRule() {
        when(movies.findById("m1")).thenReturn(Optional.of(movie()));
        when(halls.findById("h1")).thenReturn(Optional.of(hall()));

        ShowtimeRequest body = request(Map.of(SeatType.STANDARD, 13500));
        assertThrows(BusinessRuleException.class, () -> service.create(body));
        verify(showtimes, never()).findOverlapping(any(), any(), any());
        verify(showtimes, never()).save(any(Showtime.class));
    }

    @Test
    @DisplayName("create for an unknown movie is 404")
    void create_unknownMovie_notFound() {
        when(movies.findById("m1")).thenReturn(Optional.empty());

        ShowtimeRequest body = request(ALL_PRICES);
        assertThrows(NotFoundException.class, () -> service.create(body));
        verifyNoInteractions(showtimes);
    }

    @Test
    @DisplayName("create for an unknown hall is 404")
    void create_unknownHall_notFound() {
        when(movies.findById("m1")).thenReturn(Optional.of(movie()));
        when(halls.findById("h1")).thenReturn(Optional.empty());

        ShowtimeRequest body = request(ALL_PRICES);
        assertThrows(NotFoundException.class, () -> service.create(body));
        verifyNoInteractions(showtimes);
    }

    // ----------------------------------------------------------------- cancel

    @Test
    @DisplayName("cancel keeps the showtime and sets its status to CANCELLED")
    void cancel_setsStatusCancelled() {
        when(showtimes.findById("s1")).thenReturn(Optional.of(existing(ShowtimeStatus.SCHEDULED)));
        when(movies.findById("m1")).thenReturn(Optional.of(movie()));
        when(halls.findById("h1")).thenReturn(Optional.of(hall()));
        when(showtimes.save(any(Showtime.class))).thenAnswer(i -> i.getArgument(0));

        ShowtimeResponse response = service.cancel("s1");

        ArgumentCaptor<Showtime> saved = ArgumentCaptor.forClass(Showtime.class);
        verify(showtimes).save(saved.capture());
        assertEquals(ShowtimeStatus.CANCELLED, saved.getValue().getStatus());
        assertEquals(ShowtimeStatus.CANCELLED, response.status());
    }

    @Test
    @DisplayName("cancel of an already cancelled showtime returns it unchanged (idempotent) and saves nothing")
    void cancel_alreadyCancelled_idempotent() {
        when(showtimes.findById("s1")).thenReturn(Optional.of(existing(ShowtimeStatus.CANCELLED)));
        when(movies.findById("m1")).thenReturn(Optional.of(movie()));
        when(halls.findById("h1")).thenReturn(Optional.of(hall()));

        assertEquals(ShowtimeStatus.CANCELLED, service.cancel("s1").status());
        verify(showtimes, never()).save(any(Showtime.class));
    }

    @Test
    @DisplayName("cancel of a showtime that has already started is a conflict and nothing is saved")
    void cancel_started_conflict() {
        Showtime started = existing(ShowtimeStatus.SCHEDULED);
        started.setStartsAt(Instant.now().minus(Duration.ofMinutes(10)));
        when(showtimes.findById("s1")).thenReturn(Optional.of(started));

        assertThrows(ConflictException.class, () -> service.cancel("s1"));
        verify(showtimes, never()).save(any(Showtime.class));
    }

    @Test
    @DisplayName("cancel of an unknown showtime is 404")
    void cancel_unknown_notFound() {
        when(showtimes.findById("nope")).thenReturn(Optional.empty());

        assertThrows(NotFoundException.class, () -> service.cancel("nope"));
        verify(showtimes, never()).save(any(Showtime.class));
    }

    // ---------------------------------------- tombstone: what Booking sees over gRPC

    @Test
    @DisplayName("getDetails of a cancelled showtime still returns it, with status CANCELLED (tombstone)")
    void getDetails_cancelledShowtime_stillReadable() {
        when(showtimes.findById("s1")).thenReturn(Optional.of(existing(ShowtimeStatus.CANCELLED)));
        when(halls.findById("h1")).thenReturn(Optional.of(hall()));
        when(movies.findById("m1")).thenReturn(Optional.of(movie()));

        ShowtimeDetails details = service.getDetails("s1");

        assertEquals(ShowtimeStatus.CANCELLED, details.showtime().status());
        assertEquals("Neon Harbor", details.showtime().movieTitle());
        assertEquals(1, details.hall().rows().size());
    }

    @Test
    @DisplayName("getDetails of an id that never existed is 404, so Booking can tell it from a cancelled one")
    void getDetails_unknown_notFound() {
        when(showtimes.findById("nope")).thenReturn(Optional.empty());

        assertThrows(NotFoundException.class, () -> service.getDetails("nope"));
    }

    // -------------------------------------------------------------- read paths

    @Test
    @DisplayName("listForMovie asks only for SCHEDULED showtimes and fills in the hall")
    void listForMovie_onlyScheduled() {
        when(movies.findById("m1")).thenReturn(Optional.of(movie()));
        when(showtimes.findByMovieIdAndStatusAndStartsAtAfterOrderByStartsAtAsc(
                eq("m1"), eq(ShowtimeStatus.SCHEDULED), any(Instant.class)))
                .thenReturn(List.of(existing(ShowtimeStatus.SCHEDULED)));
        when(halls.findById("h1")).thenReturn(Optional.of(hall()));

        List<ShowtimeResponse> result = service.listForMovie("m1");

        assertEquals(1, result.size());
        assertEquals("Sal 1", result.get(0).hallName());
    }

    @Test
    @DisplayName("listForMovie of an unknown movie is 404 and showtimes are not queried")
    void listForMovie_unknownMovie_notFound() {
        when(movies.findById("nope")).thenReturn(Optional.empty());

        assertThrows(NotFoundException.class, () -> service.listForMovie("nope"));
        verifyNoInteractions(showtimes);
    }

    @Test
    @DisplayName("get of an unknown  showtime is 404")
    void get_unknown_notFound() {
        when(showtimes.findById("nope")).thenReturn(Optional.empty());

        assertThrows(NotFoundException.class, () -> service.get("nope"));
    }
}
