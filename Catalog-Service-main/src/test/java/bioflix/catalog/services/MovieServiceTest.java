package bioflix.catalog.services;

import bioflix.catalog.dto.MovieRequest;
import bioflix.catalog.dto.MovieResponse;
import bioflix.catalog.entity.AgeRating;
import bioflix.catalog.entity.Movie;
import bioflix.catalog.entity.MovieStatus;
import bioflix.catalog.entity.ShowtimeStatus;
import bioflix.catalog.exception.BusinessRuleException;
import bioflix.catalog.exception.ConflictException;
import bioflix.catalog.exception.NotFoundException;
import bioflix.catalog.mapper.CatalogMapper;
import bioflix.catalog.repository.MovieRepository;
import bioflix.catalog.repository.ShowtimeRepository;
import bioflix.catalog.service.CatalogValidation;
import bioflix.catalog.service.MovieService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Unit tests of MovieService : the repositories are mocked, mapper and validation are the real ones. */
@ExtendWith(MockitoExtension.class)
class MovieServiceTest {

    @Mock MovieRepository movies;
    @Mock ShowtimeRepository showtimes;

    private MovieService service;

    @BeforeEach
    void setUp() {
        service = new MovieService(movies, new CatalogMapper(), new CatalogValidation(), showtimes);
    }

    private static MovieRequest request(String slug, int minutes) {
        return new MovieRequest("Neon Harbor", slug, "Demo", minutes, AgeRating.AGE_15,
                List.of("Action"), "en", LocalDate.of(2026, 12, 1), null, MovieStatus.NOW_SHOWING);
    }

    private static Movie movie(String id, String slug) {
        return Movie.builder().id(id).title("Old title").slug(slug).durationMinutes(120)
                .ageRating(AgeRating.AGE_15).status(MovieStatus.NOW_SHOWING).build();
    }

    private static Movie deletedMovie(String id, String slug) {
        Movie m = movie(id, slug);
        m.setDeletedAt(Instant.parse("2026-11-01T10:00:00Z"));
        return m;
    }

    // ------------------------------------------------------------------ reads

    @Test
    @DisplayName("list without a status returns all movies that are not deleted, newest first")
    void list_noStatus_returnsAll() {
        when(movies.findByDeletedAtIsNullOrderByReleaseDateDesc()).thenReturn(List.of(movie("m1", "a"), movie("m2", "b")));

        assertEquals(2, service.list(null).size());
        verify(movies, never()).findByStatusAndDeletedAtIsNullOrderByReleaseDateDesc(any(MovieStatus.class));
    }

    @Test
    @DisplayName("list with a status asks the repository for that status only (deleted movies excluded)")
    void list_withStatus_filters() {
        when(movies.findByStatusAndDeletedAtIsNullOrderByReleaseDateDesc(MovieStatus.NOW_SHOWING))
                .thenReturn(List.of(movie("m1", "a")));

        assertEquals(1, service.list(MovieStatus.NOW_SHOWING).size());
        verify(movies, never()).findByDeletedAtIsNullOrderByReleaseDateDesc();
    }

    @Test
    @DisplayName("get of an unknown id is 404")
    void get_unknownId_notFound() {
        when(movies.findById("nope")).thenReturn(Optional.empty());

        assertThrows(NotFoundException.class, () -> service.get("nope"));
    }

    @Test
    @DisplayName("get of a malformed id is 404 without asking the database or repeating the id")
    void get_malformedId_notFoundWithoutDatabase() {
        NotFoundException e = assertThrows(NotFoundException.class, () -> service.get("abc\nINFO fake line"));

        assertEquals("Movie not found", e.getMessage());
        verify(movies, never()).findById(any());
    }

    @Test
    @DisplayName("get of a deleted movie (tombstone) is 404")
    void get_deleted_notFound() {
        when(movies.findById("m1")).thenReturn(Optional.of(deletedMovie("m1", "neon-harbor")));

        assertThrows(NotFoundException.class, () -> service.get("m1"));
    }

    @Test
    @DisplayName("getBySlug of a deleted movie (tombstone) is 404")
    void getBySlug_deleted_notFound() {
        when(movies.findBySlug("neon-harbor")).thenReturn(Optional.of(deletedMovie("m1", "neon-harbor")));

        assertThrows(NotFoundException.class, () -> service.getBySlug("neon-harbor"));
    }

    @Test
    @DisplayName("find (used by showtimes and gRPC) still returns a deleted movie, so old showtimes stay valid")
    void find_deleted_stillReturned() {
        when(movies.findById("m1")).thenReturn(Optional.of(deletedMovie("m1", "neon-harbor")));

        assertEquals("m1", service.find("m1").getId());
    }

    @Test
    @DisplayName("getBySlug of an unknown slug is 404")
    void getBySlug_unknown_notFound() {
        when(movies.findBySlug("nope")).thenReturn(Optional.empty());

        assertThrows(NotFoundException.class, () -> service.getBySlug("nope"));
    }

    // ----------------------------------------------------------------- create

    @Test
    @DisplayName("create saves the movie and returns it with its new id")
    void create_valid_saves() {
        when(movies.existsBySlug("neon-harbor")).thenReturn(false);
        when(movies.save(any(Movie.class))).thenAnswer(i -> {
            Movie m = i.getArgument(0);
            m.setId("m1");
            return m;
        });

        MovieResponse response = service.create(request("neon-harbor", 120));

        assertEquals("m1", response.id());
        assertEquals("neon-harbor", response.slug());
        assertEquals(MovieStatus.NOW_SHOWING, response.status());
    }

    @Test
    @DisplayName("create with a duplicate slug is a conflict and nothing is saved")
    void create_duplicateSlug_conflict() {
        when(movies.existsBySlug("neon-harbor")).thenReturn(true);

        MovieRequest body = request("neon-harbor", 120);
        assertThrows(ConflictException.class, () -> service.create(body));
        verify(movies, never()).save(any(Movie.class));
    }

    @Test
    @DisplayName("create that loses a race for the same slug (unique index) is a conflict, not a 500")
    void create_slugTakenAtTheSameMoment_conflict() {
        when(movies.existsBySlug("neon-harbor")).thenReturn(false);   // free when checked ...
        when(movies.save(any(Movie.class))).thenThrow(new DuplicateKeyException("slug"));   // ... taken when saved

        MovieRequest body = request("neon-harbor", 120);
        assertThrows(ConflictException.class, () -> service.create(body));
    }

    @Test
    @DisplayName("create with an invalid slug breaks a business rule and the slug is not even looked up")
    void create_invalidSlug_businessRule() {
        MovieRequest body = request("Bad Slug", 120);
        assertThrows(BusinessRuleException.class, () -> service.create(body));
        verify(movies, never()).existsBySlug(any());
        verify(movies, never()).save(any(Movie.class));
    }

    @Test
    @DisplayName("create with a duration below 30 minutes breaks a business rule")
    void create_durationTooShort_businessRule() {
        MovieRequest body = request("neon-harbor", 10);
        assertThrows(BusinessRuleException.class, () -> service.create(body));
        verify(movies, never()).save(any(Movie.class));
    }

    // ----------------------------------------------------------------- update

    @Test
    @DisplayName("update copies the new values onto the existing movie")
    void update_valid_updates() {
        when(movies.findById("m1")).thenReturn(Optional.of(movie("m1", "old-slug")));
        when(movies.existsBySlug("new-slug")).thenReturn(false);
        when(movies.save(any(Movie.class))).thenAnswer(i -> i.getArgument(0));

        MovieResponse response = service.update("m1", request("new-slug", 120));

        assertEquals("m1", response.id());
        assertEquals("new-slug", response.slug());
        assertEquals("Neon Harbor", response.title());
    }

    @Test
    @DisplayName("update that keeps the same slug does not check slug uniqueness")
    void update_sameSlug_noUniquenessCheck() {
        when(movies.findById("m1")).thenReturn(Optional.of(movie("m1", "neon-harbor")));
        when(movies.save(any(Movie.class))).thenAnswer(i -> i.getArgument(0));

        service.update("m1", request("neon-harbor", 120));

        verify(movies, never()).existsBySlug(any());
    }

    @Test
    @DisplayName("update to a slug that another movie uses is a conflict")
    void update_slugTaken_conflict() {
        when(movies.findById("m1")).thenReturn(Optional.of(movie("m1", "old-slug")));
        when(movies.existsBySlug("neon-harbor")).thenReturn(true);

        MovieRequest body = request("neon-harbor", 120);
        assertThrows(ConflictException.class, () -> service.update("m1", body));
        verify(movies, never()).save(any(Movie.class));
    }

    @Test
    @DisplayName("update to a slug that another request takes at the same moment is a conflict, not a 500")
    void update_slugTakenAtTheSameMoment_conflict() {
        when(movies.findById("m1")).thenReturn(Optional.of(movie("m1", "old-slug")));
        when(movies.existsBySlug("neon-harbor")).thenReturn(false);
        when(movies.save(any(Movie.class))).thenThrow(new DuplicateKeyException("slug"));

        MovieRequest body = request("neon-harbor", 120);
        assertThrows(ConflictException.class, () -> service.update("m1", body));
    }

    @Test
    @DisplayName("changing the duration while the movie has upcoming showtimes is a conflict and nothing is saved")
    void update_durationWithUpcomingShowtimes_conflict() {
        when(movies.findById("m1")).thenReturn(Optional.of(movie("m1", "neon-harbor")));   // 120 minutes
        when(showtimes.existsByMovieIdAndStatusAndStartsAtAfter(eq("m1"), eq(ShowtimeStatus.SCHEDULED), any(Instant.class)))
                .thenReturn(true);

        MovieRequest body = request("neon-harbor", 150);
        assertThrows(ConflictException.class, () -> service.update("m1", body));
        verify(movies, never()).save(any(Movie.class));
    }

    @Test
    @DisplayName("changing the duration is fine when the movie has no upcoming showtimes")
    void update_durationWithoutUpcomingShowtimes_saves() {
        when(movies.findById("m1")).thenReturn(Optional.of(movie("m1", "neon-harbor")));
        when(showtimes.existsByMovieIdAndStatusAndStartsAtAfter(eq("m1"), eq(ShowtimeStatus.SCHEDULED), any(Instant.class)))
                .thenReturn(false);
        when(movies.save(any(Movie.class))).thenAnswer(i -> i.getArgument(0));

        assertEquals(150, service.update("m1", request("neon-harbor", 150)).durationMinutes());
    }

    @Test
    @DisplayName("other changes (same duration) do not even look at the showtimes")
    void update_sameDuration_noShowtimeCheck() {
        when(movies.findById("m1")).thenReturn(Optional.of(movie("m1", "neon-harbor")));
        when(movies.save(any(Movie.class))).thenAnswer(i -> i.getArgument(0));

        service.update("m1", request("neon-harbor", 120));

        verify(showtimes, never()).existsByMovieIdAndStatusAndStartsAtAfter(any(), any(), any());
    }

    @Test
    @DisplayName("update of an unknown movie is 404")
    void update_unknown_notFound() {
        when(movies.findById("nope")).thenReturn(Optional.empty());

        MovieRequest body = request("neon-harbor", 120);
        assertThrows(NotFoundException.class, () -> service.update("nope", body));
    }

    @Test
    @DisplayName("update of a deleted movie is 404 and nothing is saved")
    void update_deleted_notFound() {
        when(movies.findById("m1")).thenReturn(Optional.of(deletedMovie("m1", "neon-harbor")));

        MovieRequest body = request("neon-harbor", 120);
        assertThrows(NotFoundException.class, () -> service.update("m1", body));
        verify(movies, never()).save(any(Movie.class));
    }

    @Test
    @DisplayName("update with an invalid duration breaks a business rule and nothing is saved")
    void update_invalidDuration_businessRule() {
        when(movies.findById("m1")).thenReturn(Optional.of(movie("m1", "neon-harbor")));

        MovieRequest body = request("neon-harbor", 10);
        assertThrows(BusinessRuleException.class, () -> service.update("m1", body));
        verify(movies, never()).save(any(Movie.class));
    }

    // ----------------------------------------------------------------- delete (tombstone)

    @Test
    @DisplayName("delete sets a tombstone (deletedAt) and keeps the document instead of removing it")
    void delete_withoutUpcomingShowtimes_setsTombstone() {
        Movie m = movie("m1", "neon-harbor");
        when(movies.findById("m1")).thenReturn(Optional.of(m));
        when(showtimes.existsByMovieIdAndStatusAndStartsAtAfter(eq("m1"), eq(ShowtimeStatus.SCHEDULED), any(Instant.class)))
                .thenReturn(false);

        service.delete("m1");

        ArgumentCaptor<Movie> saved = ArgumentCaptor.forClass(Movie.class);
        verify(movies).save(saved.capture());
        assertNotNull(saved.getValue().getDeletedAt());
        verify(movies, never()).delete(any(Movie.class));
    }

    @Test
    @DisplayName("delete of a movie with an upcoming scheduled showtime is a conflict and nothing is saved")
    void delete_withUpcomingShowtimes_conflict() {
        when(movies.findById("m1")).thenReturn(Optional.of(movie("m1", "neon-harbor")));
        when(showtimes.existsByMovieIdAndStatusAndStartsAtAfter(eq("m1"), eq(ShowtimeStatus.SCHEDULED), any(Instant.class)))
                .thenReturn(true);

        assertThrows(ConflictException.class, () -> service.delete("m1"));
        verify(movies, never()).save(any(Movie.class));
    }

    @Test
    @DisplayName("delete of an unknown movie is 404")
    void delete_unknown_notFound() {
        when(movies.findById("nope")).thenReturn(Optional.empty());

        assertThrows(NotFoundException.class, () -> service.delete("nope"));
        verify(showtimes, never()).existsByMovieIdAndStatusAndStartsAtAfter(any(), any(), any());
    }

    @Test
    @DisplayName("deleting an already deleted movie is 404 (the tombstone is not changed)")
    void delete_alreadyDeleted_notFound() {
        when(movies.findById("m1")).thenReturn(Optional.of(deletedMovie("m1", "neon-harbor")));

        assertThrows(NotFoundException.class, () -> service.delete("m1"));
        verify(movies, never()).save(any(Movie.class));
    }

    @Test
    @DisplayName("the slug of a deleted movie stays reserved: a new movie with it is a conflict")
    void create_slugOfDeletedMovie_conflict() {
        when(movies.existsBySlug("neon-harbor")).thenReturn(true);   // the tombstone still holds the slug

        MovieRequest body = request("neon-harbor", 120);
        assertThrows(ConflictException.class, () -> service.create(body));
    }
}
