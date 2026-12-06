package bioflix.catalog.service;

import bioflix.catalog.dto.MovieRequest;
import bioflix.catalog.dto.MovieResponse;
import bioflix.catalog.entity.Movie;
import bioflix.catalog.entity.MovieStatus;
import bioflix.catalog.entity.ShowtimeStatus;
import bioflix.catalog.exception.BusinessRuleException;
import bioflix.catalog.exception.ConflictException;
import bioflix.catalog.exception.NotFoundException;
import bioflix.catalog.mapper.CatalogMapper;
import bioflix.catalog.repository.MovieRepository;
import bioflix.catalog.repository.ShowtimeRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class MovieService {

    /** Name used in "Movie not found" errors. */
    private static final String MOVIE = "Movie";

    private final MovieRepository movies;
    private final CatalogMapper mapper;
    private final CatalogValidation validation;
    private final ShowtimeRepository showtimes;

    public List<MovieResponse> list(MovieStatus status) {
        List<Movie> result = status == null
                ? movies.findByDeletedAtIsNullOrderByReleaseDateDesc()
                : movies.findByStatusAndDeletedAtIsNullOrderByReleaseDateDesc(status);
        return result.stream().map(mapper::toResponse).toList();
    }

    public MovieResponse get(String id) {
        return mapper.toResponse(findActive(id));
    }

    public MovieResponse getBySlug(String slug) {
        return movies.findBySlug(Ids.require(slug, MOVIE))
                .filter(m -> !m.isDeleted())
                .map(mapper::toResponse)
                .orElseThrow(() -> new NotFoundException(MOVIE, slug));
    }

    public MovieResponse create(MovieRequest request) {
        validate(request);
        if (movies.existsBySlug(request.slug())) {
            throw slugTaken(request.slug());
        }
        Movie saved = save(mapper.toEntity(request), request.slug());
        log.info("Movie created: id={} slug={}", saved.getId(), saved.getSlug());
        return mapper.toResponse(saved);
    }

    @CacheEvict(cacheNames = "movies", key = "#id")
    public MovieResponse update(String id, MovieRequest request) {
        Movie movie = findActive(id);
        validate(request);
        if (!movie.getSlug().equals(request.slug()) && movies.existsBySlug(request.slug())) {
            throw slugTaken(request.slug());
        }
        // A showtime stores its end time (start + duration + ads) when it is created. A new duration would make the
        // end time of upcoming showtimes wrong – for the hall-overlap check and for booking – so it is refused.
        if (request.durationMinutes() != movie.getDurationMinutes() && hasUpcomingShowtimes(id)) {
            throw new ConflictException("Movie " + movie.getSlug()
                    + " has upcoming showtimes; cancel them before changing the duration");
        }
        mapper.update(movie, request);
        Movie saved = save(movie, request.slug());
        log.info("Movie updated: id={} slug={}", saved.getId(), saved.getSlug());
        return mapper.toResponse(saved);
    }

    /**
     * Soft delete with a tombstone: the movie gets a deletedAt timestamp instead of being removed. Existing
     * showtimes and bookings keep pointing to a real movie, and the slug stays reserved. A movie that still has
     * an upcoming scheduled showtime cannot be deleted - cancel the showtime first.
     */
    @CacheEvict(cacheNames = "movies", key = "#id")
    public void delete(String id) {
        Movie movie = findActive(id);
        if (hasUpcomingShowtimes(id)) {
            throw new ConflictException("Movie " + movie.getSlug()
                    + " has upcoming showtimes; cancel them before deleting the movie");
        }
        movie.setDeletedAt(Instant.now());
        movies.save(movie);
        log.info("Movie deleted (tombstone): id={} slug={}", id, movie.getSlug());
    }

    /**
     * Used by the other services, which need the entity (ShowtimeService, so also the gRPC call).
     * Also returns deleted movies (tombstones), so existing showtimes and bookings can still be shown.
     * Cached per movie id. Only calls from other beans go through the cache; calls inside this
     * class skip it on purpose, because update() changes the entity it loads.
     */
    @Cacheable(cacheNames = "movies", key = "#id")
    public Movie find(String id) {
        return movies.findById(Ids.require(id, MOVIE)).orElseThrow(() -> new NotFoundException(MOVIE, id));
    }

    /** Like find, but a deleted movie (tombstone) counts as not found. Used by the public movie API. */
    public Movie findActive(String id) {
        return movies.findById(Ids.require(id, MOVIE))
                .filter(m -> !m.isDeleted())
                .orElseThrow(() -> new NotFoundException(MOVIE, id));
    }

    /**
     * The slug check above and the save are two steps. If another request takes the same slug in between, the
     * unique index on slug stops this save – that is the same conflict (409), not a server error.
     */
    private Movie save(Movie movie, String slug) {
        try {
            return movies.save(movie);
        } catch (DuplicateKeyException e) {
            throw slugTaken(slug);
        }
    }

    private boolean hasUpcomingShowtimes(String movieId) {
        return showtimes.existsByMovieIdAndStatusAndStartsAtAfter(movieId, ShowtimeStatus.SCHEDULED, Instant.now());
    }

    private static ConflictException slugTaken(String slug) {
        return new ConflictException("Slug already in use: " + slug);
    }

    private void validate(MovieRequest request) {
        List<String> errors = new ArrayList<>(validation.validateSlug(request.slug()));
        errors.addAll(validation.validateDuration(request.durationMinutes()));
        if (!errors.isEmpty()) {
            throw new BusinessRuleException(String.join("; ", errors));
        }
    }
}