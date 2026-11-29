package bioflix.catalog.services;

import bioflix.catalog.dto.MovieRequest;
import bioflix.catalog.dto.MovieResponse;
import bioflix.catalog.entity.AgeRating;
import bioflix.catalog.entity.Movie;
import bioflix.catalog.entity.MovieStatus;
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
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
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

    // ------------------------------------------------------------------ reads

    @Test
    @DisplayName("list without a status returns all movies")
    void list_noStatus_returnsAll() {
        when(movies.findAll()).thenReturn(List.of(movie("m1", "a"), movie("m2", "b")));

        assertEquals(2, service.list(null).size());
        verify(movies, never()).findByStatusOrderByReleaseDateDesc(any(MovieStatus.class));
    }

    @Test
    @DisplayName("list with a status asks the repository for that status only")
    void list_withStatus_filters() {
        when(movies.findByStatusOrderByReleaseDateDesc(MovieStatus.NOW_SHOWING))
                .thenReturn(List.of(movie("m1", "a")));

        assertEquals(1, service.list(MovieStatus.NOW_SHOWING).size());
        verify(movies, never()).findAll();
    }

    @Test
    @DisplayName("get of an unknown id is 404")
    void get_unknownId_notFound() {
        when(movies.findById("nope")).thenReturn(Optional.empty());

        assertThrows(NotFoundException.class, () -> service.get("nope"));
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

        assertThrows(ConflictException.class, () -> service.create(request("neon-harbor", 120)));
        verify(movies, never()).save(any(Movie.class));
    }

    @Test
    @DisplayName("create with an invalid slug breaks a business rule and the slug is not even looked up")
    void create_invalidSlug_businessRule() {
        assertThrows(BusinessRuleException.class, () -> service.create(request("Bad Slug", 120)));
        verify(movies, never()).existsBySlug(any());
        verify(movies, never()).save(any(Movie.class));
    }

    @Test
    @DisplayName("create with a duration below 30 minutes breaks a business rule")
    void create_durationTooShort_businessRule() {
        assertThrows(BusinessRuleException.class, () -> service.create(request("neon-harbor", 10)));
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

        assertThrows(ConflictException.class, () -> service.update("m1", request("neon-harbor", 120)));
        verify(movies, never()).save(any(Movie.class));
    }

    @Test
    @DisplayName("update of an unknown movie is 404")
    void update_unknown_notFound() {
        when(movies.findById("nope")).thenReturn(Optional.empty());

        assertThrows(NotFoundException.class, () -> service.update("nope", request("neon-harbor", 120)));
    }

    @Test
    @DisplayName("update with an invalid duration breaks a business rule and nothing is saved")
    void update_invalidDuration_businessRule() {
        when(movies.findById("m1")).thenReturn(Optional.of(movie("m1", "neon-harbor")));

        assertThrows(BusinessRuleException.class, () -> service.update("m1", request("neon-harbor", 10)));
        verify(movies, never()).save(any(Movie.class));
    }

    // ----------------------------------------------------------------- delete

    @Test
    @DisplayName("delete of a movie without showtimes removes it")
    void delete_withoutShowtimes_deletes() {
        Movie m = movie("m1", "neon-harbor");
        when(movies.findById("m1")).thenReturn(Optional.of(m));
        when(showtimes.existsByMovieId("m1")).thenReturn(false);

        service.delete("m1");

        verify(movies).delete(m);
    }

    @Test
    @DisplayName("delete of a movie that still has showtimes is a conflict and nothing is deleted")
    void delete_withShowtimes_conflict() {
        when(movies.findById("m1")).thenReturn(Optional.of(movie("m1", "neon-harbor")));
        when(showtimes.existsByMovieId("m1")).thenReturn(true);

        assertThrows(ConflictException.class, () -> service.delete("m1"));
        verify(movies, never()).delete(any(Movie.class));
    }

    @Test
    @DisplayName("delete of an unknown movie is 404")
    void delete_unknown_notFound() {
        when(movies.findById("nope")).thenReturn(Optional.empty());

        assertThrows(NotFoundException.class, () -> service.delete("nope"));
        verify(showtimes, never()).existsByMovieId(any());
    }
}
