package bioflix.catalog.services;

import bioflix.catalog.dto.MovieRequest;
import bioflix.catalog.entity.AgeRating;
import bioflix.catalog.entity.Hall;
import bioflix.catalog.entity.Movie;
import bioflix.catalog.entity.MovieStatus;
import bioflix.catalog.mapper.CatalogMapper;
import bioflix.catalog.repository.HallRepository;
import bioflix.catalog.repository.MovieRepository;
import bioflix.catalog.repository.ShowtimeRepository;
import bioflix.catalog.service.CatalogValidation;
import bioflix.catalog.service.HallService;
import bioflix.catalog.service.MovieService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.caffeine.CaffeineCacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Checks the cache annotations with a real Spring proxy, but mocked repositories (no database needed). */
@SpringJUnitConfig(CachingTest.TestConfig.class)
class CachingTest {

    /** @TestConfiguration is skipped by component scanning, so the @SpringBootTest tests never pick it up. */
    @TestConfiguration
    @EnableCaching
    @Import({CatalogMapper.class, CatalogValidation.class})
    static class TestConfig {
        @Bean CacheManager cacheManager() { return new CaffeineCacheManager("movies", "halls"); }
        @Bean MovieRepository movieRepository() { return mock(MovieRepository.class); }
        @Bean HallRepository hallRepository() { return mock(HallRepository.class); }
        @Bean ShowtimeRepository showtimeRepository() { return mock(ShowtimeRepository.class); }
        @Bean MovieService movieService(MovieRepository m, CatalogMapper mapper,
                                        CatalogValidation v, ShowtimeRepository s) {
            return new MovieService(m, mapper, v, s);
        }
        @Bean HallService hallService(HallRepository h, CatalogMapper mapper, CatalogValidation v) {
            return new HallService(h, mapper, v);
        }
    }

    @Autowired MovieService movieService;
    @Autowired HallService hallService;
    @Autowired MovieRepository movies;
    @Autowired HallRepository halls;
    @Autowired ShowtimeRepository showtimes;
    @Autowired CacheManager cacheManager;

    @BeforeEach
    void clean() {
        reset(movies, halls, showtimes);
        cacheManager.getCacheNames().forEach(n -> cacheManager.getCache(n).clear());
    }

    private static Movie movie() {
        return Movie.builder().id("m1").title("Neon Harbor").slug("neon-harbor").durationMinutes(120)
                .ageRating(AgeRating.AGE_15).status(MovieStatus.NOW_SHOWING).build();
    }

    private static MovieRequest request() {
        return new MovieRequest("Neon Harbor", "neon-harbor", "Demo", 120, AgeRating.AGE_15,
                List.of("Action"), "en", LocalDate.of(2026, 12, 1), null, MovieStatus.NOW_SHOWING);
    }

    @Test
    @DisplayName("Reading the same movie twice only hits the database once")
    void movie_isCached() {
        when(movies.findById("m1")).thenReturn(Optional.of(movie()));

        movieService.find("m1");
        movieService.find("m1");

        verify(movies, times(1)).findById("m1");
    }

    @Test
    @DisplayName("Reading the same hall twice only hits the database once")
    void hall_isCached() {
        when(halls.findById("h1")).thenReturn(Optional.of(Hall.builder().id("h1").name("Sal 1").build()));

        hallService.find("h1");
        hallService.find("h1");

        verify(halls, times(1)).findById("h1");
    }

    @Test
    @DisplayName("Updating a movie removes it from the cache, so the next read gets the new data")
    void update_evictsMovie() {
        when(movies.findById("m1")).thenReturn(Optional.of(movie()));
        when(movies.save(any(Movie.class))).thenAnswer(i -> i.getArgument(0));
        movieService.find("m1");

        movieService.update("m1", request());
        clearInvocations(movies);
        movieService.find("m1");

        verify(movies, times(1)).findById("m1");
    }

    @Test
    @DisplayName("Deleting a movie removes it from the cache")
    void delete_evictsMovie() {
        when(movies.findById("m1")).thenReturn(Optional.of(movie()));
        when(showtimes.existsByMovieId("m1")).thenReturn(false);
        movieService.find("m1");

        movieService.delete("m1");
        clearInvocations(movies);
        movieService.find("m1");

        verify(movies, times(1)).findById("m1");
    }
}