package bioflix.catalog.services;

import bioflix.catalog.entity.AgeRating;
import bioflix.catalog.entity.Hall;
import bioflix.catalog.entity.Movie;
import bioflix.catalog.entity.MovieStatus;
import bioflix.catalog.entity.Showtime;
import bioflix.catalog.entity.ShowtimeStatus;
import bioflix.catalog.migration.V002SeedDemoData;
import bioflix.catalog.migration.V003UniqueHallNamePerCinema;
import bioflix.catalog.migration.V004RefreshDemoShowtimes;
import bioflix.catalog.repository.HallRepository;
import bioflix.catalog.repository.MovieRepository;
import bioflix.catalog.repository.ShowtimeRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.core.env.Environment;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.IndexInfo;
import org.springframework.mock.env.MockEnvironment;
import org.testcontainers.containers.MongoDBContainer;   // 2.x: org.testcontainers.mongodb.MongoDBContainer
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.seed-data=false",   // start with an empty database (checked in seedIsSkippedWhenSwitchedOff)
        // a free port for the gRPC server, so the test also runs while catalog (or a port-forward) uses 9090
        "spring.grpc.server.port=0",
        // only in this test: list the checks in the probe groups, so the test can see what they contain
        "management.endpoint.health.group.liveness.show-components=always",
        "management.endpoint.health.group.readiness.show-components=always"})
@Testcontainers
class CatalogMongoTest {

    @Container
    @ServiceConnection
    static MongoDBContainer mongo = new MongoDBContainer("mongo:7.0");

    @Autowired
    MovieRepository movies;
    @Autowired
    ShowtimeRepository showtimes;
    @Autowired
    HallRepository halls;
    @Autowired
    Environment environment;
    @Autowired
    MongoTemplate mongoTemplate;

    @BeforeEach
    @AfterEach
        void clean() {
            showtimes.deleteAll();
            movies.deleteAll();
        }

    private Movie movie(String slug) {
        return Movie.builder().title("T").slug(slug).durationMinutes(100)
                .ageRating(AgeRating.A).genres(List.of("Drama"))
                .releaseDate(LocalDate.now(ZoneOffset.UTC)).status(MovieStatus.NOW_SHOWING).build();
    }

    @Test
    @DisplayName("app.seed-data=false: the seed migration inserts no demo data")
    void seedIsSkippedWhenSwitchedOff() {
        // clean() removes movies and showtimes before each test, but not halls – the two demo halls would still be here
        assertFalse(halls.existsByCinema_NameAndName("Bioflix Nørreport", "Sal 1"));
        assertFalse(halls.existsByCinema_NameAndName("Bioflix Nørreport", "Sal 2"));
    }

    @Test
    @DisplayName("The unique index on slug rejects a second movie with the same slug")
    void slugIsUnique() {
        movies.save(movie("neon-harbor"));

        Movie duplicate = movie("neon-harbor");
        assertThrows(DuplicateKeyException.class, () -> movies.save(duplicate));
    }

    @Test
    @DisplayName("Migration V003: a hall name is unique within a cinema, but may exist in another cinema")
    void hallNameIsUniquePerCinema() {
        String name = "Sal " + UUID.randomUUID();
        halls.save(hall(name, "Bioflix Nørreport"));

        Hall duplicate = hall(name, "Bioflix Nørreport");
        assertThrows(DuplicateKeyException.class, () -> halls.save(duplicate));
        assertEquals(true, halls.existsByCinema_NameAndName("Bioflix Nørreport", name));
        halls.save(hall(name, "Bioflix Aarhus"));   // same name, other cinema: allowed
    }

    private static Hall hall(String name, String cinema) {
        return Hall.builder().name(name).cinema(new Hall.CinemaInfo(cinema, "København")).capacity(0)
                .rows(List.of()).build();
    }

    @Test
    @DisplayName("A deleted movie (tombstone) stays in the database but is left out of the lists")
    void tombstoneKeepsDocument() {
        Movie kept = movies.save(movie("kept-movie"));
        Movie gone = movie("gone-movie");
        gone.setDeletedAt(Instant.now());
        gone = movies.save(gone);

        assertEquals(List.of(kept.getId()), movies.findByDeletedAtIsNullOrderByReleaseDateDesc().stream().map(Movie::getId).toList());
        assertEquals(List.of(kept.getId()), movies.findByStatusAndDeletedAtIsNullOrderByReleaseDateDesc(
                MovieStatus.NOW_SHOWING).stream().map(Movie::getId).toList());
        assertEquals(2, movies.count());
        assertEquals(gone.getId(), movies.findById(gone.getId()).orElseThrow().getId());
    }

    @Test
    @DisplayName("Only an upcoming scheduled showtime blocks deleting the movie")
    void upcomingShowtimeBlocksDelete() {
        Movie m = movies.save(movie("blocked-movie"));
        Instant now = Instant.now();
        showtimes.save(showtime(m.getId(), now.minusSeconds(3600), ShowtimeStatus.SCHEDULED));
        showtimes.save(showtime(m.getId(), now.plusSeconds(3600), ShowtimeStatus.CANCELLED));

        assertEquals(false, showtimes.existsByMovieIdAndStatusAndStartsAtAfter(m.getId(), ShowtimeStatus.SCHEDULED, now));

        showtimes.save(showtime(m.getId(), now.plusSeconds(7200), ShowtimeStatus.SCHEDULED));

        assertEquals(true, showtimes.existsByMovieIdAndStatusAndStartsAtAfter(m.getId(), ShowtimeStatus.SCHEDULED, now));
    }

    @Test
    @DisplayName("Only scheduled, future showtimes of the movie are returned, earliest first")
    void upcomingShowtimes() {
        Movie m = movies.save(movie("paper-moons"));
        Instant now = Instant.now();
        Showtime later = showtimes.save(showtime(m.getId(), now.plusSeconds(7200), ShowtimeStatus.SCHEDULED));
        Showtime sooner = showtimes.save(showtime(m.getId(), now.plusSeconds(3600), ShowtimeStatus.SCHEDULED));
        showtimes.save(showtime(m.getId(), now.plusSeconds(1800), ShowtimeStatus.CANCELLED));
        showtimes.save(showtime(m.getId(), now.minusSeconds(3600), ShowtimeStatus.SCHEDULED));

        List<Showtime> result = showtimes.findByMovieIdAndStatusAndStartsAtAfterOrderByStartsAtAsc(
                m.getId(), ShowtimeStatus.SCHEDULED, now);

        assertEquals(List.of(sooner.getId(), later.getId()),
                result.stream().map(Showtime::getId).toList());
    }

    private Showtime showtime(String movieId, Instant startsAt, ShowtimeStatus status) {
        return Showtime.builder().movieId(movieId).hallId("66f000000000000000000001")
                .startsAt(startsAt).endsAt(startsAt.plusSeconds(7200))
                .currency("DKK").status(status).build();
    }

    @Test
    @DisplayName("findOverlapping finds a scheduled showtime in the same hall and window")
    void overlappingShowtimeIsFound() {
        Movie m = movies.save(movie("overlap-check"));
        String hallId = "66f000000000000000000001";
        Instant start = Instant.now().plusSeconds(3600);
        showtimes.save(Showtime.builder().movieId(m.getId()).hallId(hallId)
                .startsAt(start).endsAt(start.plusSeconds(7200))
                .currency("DKK").status(ShowtimeStatus.SCHEDULED).build());

        List<Showtime> overlapping = showtimes.findOverlapping(
                hallId, start.plusSeconds(600), start.plusSeconds(1800));

        assertEquals(1, overlapping.size());
    }

    // Boundary-value analysis of the overlap rule, run against the real query (ShowtimeRepository.findOverlapping).
    // Existing scheduled showtime in the hall: 18:00 - 20:00. Back-to-back showtimes do not overlap.
    @ParameterizedTest
    @CsvSource({
            "2027-11-17T16:00:00Z, 2027-11-17T17:59:59Z, false",   // Ends 1 second before existing starts
            "2027-11-17T16:00:00Z, 2027-11-17T18:00:00Z, false",   // Ends exactly when existing starts
            "2027-11-17T16:00:00Z, 2027-11-17T18:00:01Z, true",    // Ends 1 second into existing
            "2027-11-17T20:00:01Z, 2027-11-17T22:00:00Z, false",   // Starts 1 second after existing ends
            "2027-11-17T20:00:00Z, 2027-11-17T22:00:00Z, false",   // Starts exactly when existing ends
            "2027-11-17T19:59:59Z, 2027-11-17T22:00:00Z, true",    // Starts 1 second before existing ends
            "2027-11-17T19:00:00Z, 2027-11-17T22:00:00Z, true",    // Starts inside, ends after
            "2027-11-17T16:00:00Z, 2027-11-17T19:00:00Z, true",    // Starts before, ends inside
            "2027-11-17T18:30:00Z, 2027-11-17T19:30:00Z, true",    // Inside existing
            "2027-11-17T17:00:00Z, 2027-11-17T21:00:00Z, true",    // Around existing
            "2027-11-17T18:00:00Z, 2027-11-17T20:00:00Z, true",    // Identical
            "2027-11-17T10:00:00Z, 2027-11-17T12:00:00Z, false",   // Well before
            "2027-11-17T22:00:00Z, 2027-11-17T23:00:00Z, false"    // Well after
    })
    @DisplayName("findOverlapping: boundary values, including back-to-back showtimes")
    void overlapBoundaries(Instant newStart, Instant newEnd, boolean expected) {
        Movie m = movies.save(movie("boundary-" + UUID.randomUUID().toString().substring(0, 8)));
        String hallId = "66f000000000000000000002";
        showtimes.save(Showtime.builder().movieId(m.getId()).hallId(hallId)
                .startsAt(Instant.parse("2027-11-17T18:00:00Z")).endsAt(Instant.parse("2027-11-17T20:00:00Z"))
                .currency("DKK").status(ShowtimeStatus.SCHEDULED).build());

        assertEquals(expected, !showtimes.findOverlapping(hallId, newStart, newEnd).isEmpty());
    }

    @Test
    @DisplayName("findOverlapping ignores cancelled showtimes, so a cancelled slot can be reused")
    void cancelledShowtimeDoesNotOverlap() {
        Movie m = movies.save(movie("cancelled-slot"));
        String hallId = "66f000000000000000000003";
        Instant start = Instant.parse("2027-11-17T18:00:00Z");
        showtimes.save(Showtime.builder().movieId(m.getId()).hallId(hallId)
                .startsAt(start).endsAt(start.plusSeconds(7200))
                .currency("DKK").status(ShowtimeStatus.CANCELLED).build());

        assertEquals(List.of(), showtimes.findOverlapping(hallId, start, start.plusSeconds(7200)));
    }

    // ---------------------------------------------------------------- Kubernetes probes

    @Test
    @DisplayName("Liveness probe does not include MongoDB, readiness does (no restart storm when Mongo is down)")
    void probesSeparateLivenessFromMongo() throws Exception {
        HttpResponse<String> liveness = get("/actuator/health/liveness");
        HttpResponse<String> readiness = get("/actuator/health/readiness");

        assertEquals(200, liveness.statusCode(), liveness.body());
        assertFalse(liveness.body().contains("mongo"), liveness.body());
        assertEquals(200, readiness.statusCode(), readiness.body());
        assertTrue(readiness.body().contains("mongo"), readiness.body());
    }

    private HttpResponse<String> get(String path) throws Exception {
        String url = "http://localhost:" + environment.getProperty("local.server.port") + path;
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(url)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    // ---------------------------------------------------------------- migrations run on purpose

    @Test
    @DisplayName("Seed migration (switch on): inserts the demo data once, skips a database with data, rollback removes it")
    void seedInsertsDemoDataAndRollbackRemovesIt() {
        halls.deleteAll();   // the seed only runs on an empty catalog (movies and showtimes are removed by clean())
        V002SeedDemoData seed = new V002SeedDemoData();
        MockEnvironment seedOn = new MockEnvironment().withProperty("app.seed-data", "true");
        Instant now = Instant.now();

        seed.execute(mongoTemplate, seedOn);

        assertEquals(3, movies.count());
        assertEquals(2, halls.count());
        assertEquals(12, showtimes.count());
        assertTrue(movies.findBySlug("neon-harbor").isPresent());
        assertTrue(showtimes.findAll().stream().allMatch(s -> s.getStatus() == ShowtimeStatus.SCHEDULED
                && s.getStartsAt().isAfter(now) && s.getEndsAt().isAfter(s.getStartsAt())));

        seed.execute(mongoTemplate, seedOn);   // a database with data is left alone
        assertEquals(3, movies.count());

        seed.rollback(mongoTemplate);
        assertEquals(0, movies.count());
        assertEquals(0, halls.count());
        assertEquals(0, showtimes.count());
    }

    @Test
    @DisplayName("Seed migration (switch off): inserts nothing, even into an empty database")
    void seedSwitchedOffInsertsNothing() {
        halls.deleteAll();

        new V002SeedDemoData().execute(mongoTemplate, new MockEnvironment().withProperty("app.seed-data", "false"));

        assertEquals(0, movies.count());
        assertEquals(0, halls.count());
    }

    @Test
    @DisplayName("Migration V004: tops up upcoming demo showtimes on every start, never twice and never in a busy hall")
    void refreshDemoShowtimes() {
        halls.deleteAll();
        MockEnvironment seedOn = new MockEnvironment().withProperty("app.seed-data", "true");
        new V002SeedDemoData().execute(mongoTemplate, seedOn);
        showtimes.deleteAll();   // like a database seeded weeks ago: no upcoming demo showtimes left
        V004RefreshDemoShowtimes refresh = new V004RefreshDemoShowtimes();
        Instant now = Instant.now();

        refresh.execute(mongoTemplate, seedOn);
        assertEquals(12, showtimes.count());
        assertTrue(showtimes.findAll().stream().allMatch(s -> s.getStatus() == ShowtimeStatus.SCHEDULED
                && s.getStartsAt().isAfter(now)));

        refresh.execute(mongoTemplate, seedOn);   // runs on every start, but creates nothing twice
        assertEquals(12, showtimes.count());
        halls.deleteAll();
    }

    @Test
    @DisplayName("Migration V004: does nothing when the seed is switched off or the demo data is missing")
    void refreshDemoShowtimesSkips() {
        halls.deleteAll();
        V004RefreshDemoShowtimes refresh = new V004RefreshDemoShowtimes();
        MockEnvironment seedOn = new MockEnvironment().withProperty("app.seed-data", "true");

        refresh.execute(mongoTemplate, seedOn);   // no demo movies or halls in the catalog
        assertEquals(0, showtimes.count());

        new V002SeedDemoData().execute(mongoTemplate, seedOn);
        showtimes.deleteAll();
        refresh.execute(mongoTemplate, new MockEnvironment().withProperty("app.seed-data", "false"));
        assertEquals(0, showtimes.count());
        refresh.rollback(mongoTemplate);
        halls.deleteAll();
    }

    @Test
    @DisplayName("Migration V003: skips the unique index while duplicates exist, creates it without them, rollback drops it")
    void uniqueHallIndexMigration() {
        V003UniqueHallNamePerCinema migration = new V003UniqueHallNamePerCinema();
        String name = "Dup " + UUID.randomUUID();
        try {
            migration.rollback(mongoTemplate);                         // start without the index
            assertFalse(hasHallIndex());
            halls.save(hall(name, "Bioflix Dup"));
            halls.save(hall(name, "Bioflix Dup"));                     // allowed while there is no index

            migration.execute(mongoTemplate);                          // duplicates: index is skipped, no crash
            assertFalse(hasHallIndex());

            halls.deleteAll(halls.findAll().stream().filter(h -> name.equals(h.getName())).toList());
            migration.execute(mongoTemplate);                          // no duplicates: index is created
            assertTrue(hasHallIndex());

            migration.rollback(mongoTemplate);
            assertFalse(hasHallIndex());
            migration.rollback(mongoTemplate);                         // nothing to drop: no error
        } finally {
            halls.deleteAll(halls.findAll().stream().filter(h -> name.equals(h.getName())).toList());
            if (!hasHallIndex()) {
                migration.execute(mongoTemplate);                      // leave the index for the other tests
            }
        }
    }

    private boolean hasHallIndex() {
        return mongoTemplate.indexOps("halls").getIndexInfo().stream()
                .map(IndexInfo::getName).anyMatch("cinema_hall_name"::equals);
    }
}
