package bioflix.catalog.migration;

import bioflix.catalog.entity.AgeRating;
import bioflix.catalog.entity.Hall;
import bioflix.catalog.entity.Movie;
import bioflix.catalog.entity.MovieStatus;
import bioflix.catalog.entity.SeatType;
import bioflix.catalog.entity.ShowFormat;
import bioflix.catalog.entity.Showtime;
import bioflix.catalog.entity.ShowtimeStatus;
import io.mongock.api.annotations.ChangeUnit;
import io.mongock.api.annotations.Execution;
import io.mongock.api.annotations.RollbackExecution;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.env.Environment;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Demo data: 3 movies, 2 halls and 12 showtimes (the next 3 days). Only inserted if the catalog is empty.
 * V004RefreshDemoShowtimes tops up the showtimes on every start, so the demo never runs out of upcoming showtimes.
 */
@Slf4j
@ChangeUnit(id = "seed-demo-data", order = "002", author = "teodora")
public class V002SeedDemoData {

    private static final int BUFFER_MINUTES = 25;
    private static final Map<SeatType, Integer> PRICES = Map.of(
            SeatType.STANDARD, 13500,
            SeatType.VIP, 17500,
            SeatType.WHEELCHAIR, 13500);
    static final String LIGHTHOUSE_SLUG = "the-last-lighthouse";
    static final String NEON_SLUG = "neon-harbor";
    static final String SAL_1 = "Sal 1";
    static final String SAL_2 = "Sal 2";
    static final String CINEMA = "Bioflix Nørreport";
    private static final List<String> SEED_SLUGS = List.of(LIGHTHOUSE_SLUG, NEON_SLUG, "paper-moons");

    /** Switch for the demo data (application.yml: app.seed-data, env: APP_SEED_DATA). On by default. */
    static final String SEED_PROPERTY = "app.seed-data";

    /**
     * Mongock passes in Spring beans by type, so the Environment gives access to app.seed-data.
     * NB: Mongock records this migration as done even when it is skipped, so switching the seed on later does not
     * insert demo data into an existing database – start with an empty database for that.
     */
    @Execution
    public void execute(MongoTemplate mongo, Environment environment) {
        if (Boolean.FALSE.equals(environment.getProperty(SEED_PROPERTY, Boolean.class, true))) {
            log.info("Seed skipped: {} is false", SEED_PROPERTY);
            return;
        }
        if (mongo.count(new Query(), Movie.class) > 0
                || mongo.count(new Query(), Hall.class) > 0
                || mongo.count(new Query(), Showtime.class) > 0) {
            log.info("Seed skipped: catalog database already has data");
            return;
        }

        Movie lighthouse = mongo.save(movie("The Last Lighthouse", LIGHTHOUSE_SLUG,
                166, AgeRating.AGE_11, List.of("Drama", "Mystery"), MovieStatus.NOW_SHOWING));
        Movie neon = mongo.save(movie("Neon Harbor", NEON_SLUG,
                120, AgeRating.AGE_15, List.of("Action", "Thriller"), MovieStatus.NOW_SHOWING));
        mongo.save(movie("Paper Moons", "paper-moons",
                95, AgeRating.A, List.of("Animation", "Family"), MovieStatus.COMING_SOON));

        Hall sal1 = mongo.save(hall(SAL_1, CINEMA, "København", 6, 10));
        Hall sal2 = mongo.save(hall(SAL_2, CINEMA, "København", 4, 8));

        List<Showtime> schedule = demoShowtimes(lighthouse, sal1, neon, sal2);
        schedule.forEach(mongo::save);
        log.info("Seeded 3 movies, 2 halls and {} showtimes", schedule.size());
    }

    /** The demo schedule for the next 3 days (UTC): 4 showtimes a day. Also used by V004RefreshDemoShowtimes. */
    static List<Showtime> demoShowtimes(Movie lighthouse, Hall sal1, Movie neon, Hall sal2) {
        List<Showtime> schedule = new ArrayList<>();
        for (int day = 1; day <= 3; day++) {
            schedule.add(showtime(lighthouse, sal1, day, LocalTime.of(16, 0), ShowFormat.TWO_D));
            schedule.add(showtime(lighthouse, sal1, day, LocalTime.of(19, 30), ShowFormat.TWO_D));
            schedule.add(showtime(neon, sal2, day, LocalTime.of(17, 0), ShowFormat.IMAX));
            schedule.add(showtime(neon, sal2, day, LocalTime.of(20, 30), ShowFormat.IMAX));
        }
        return schedule;
    }

    @RollbackExecution
    public void rollback(MongoTemplate mongo) {
        List<String> movieIds = mongo.find(
                        Query.query(Criteria.where("slug").in(SEED_SLUGS)), Movie.class)
                .stream().map(Movie::getId).toList();
        if (!movieIds.isEmpty()) {
            mongo.remove(Query.query(Criteria.where("movieId").in(movieIds)), Showtime.class);
        }
        mongo.remove(Query.query(Criteria.where("slug").in(SEED_SLUGS)), Movie.class);
        mongo.remove(Query.query(Criteria.where("name").in(SAL_1, SAL_2)), Hall.class);
    }

    private Movie movie(String title, String slug, int minutes, AgeRating rating,
                        List<String> genres, MovieStatus status) {
        return Movie.builder()
                .title(title)
                .slug(slug)
                .description("Demo movie: " + title)
                .durationMinutes(minutes)
                .ageRating(rating)
                .genres(genres)
                .originalLanguage("en")
                .releaseDate(LocalDate.now(ZoneOffset.UTC))   // UTC like the showtimes, not the machine's zone
                .status(status)
                .build();
    }

    /** Row A starts with a wheelchair seat, the last row is VIP, everything else is standard. */
    private Hall hall(String name, String cinemaName, String city, int rowCount, int seatsPerRow) {
        List<Hall.SeatRow> rows = new ArrayList<>();
        for (int r = 0; r < rowCount; r++) {
            String label = String.valueOf((char) ('A' + r));
            List<Hall.Seat> seats = new ArrayList<>();
            for (int n = 1; n <= seatsPerRow; n++) {
                SeatType type = SeatType.STANDARD;
                if (r == 0 && n == 1) {
                    type = SeatType.WHEELCHAIR;
                } else if (r == rowCount - 1) {
                    type = SeatType.VIP;
                }
                seats.add(new Hall.Seat(n, type));
            }
            rows.add(new Hall.SeatRow(label, seats));
        }
        return Hall.builder()
                .name(name)
                .cinema(new Hall.CinemaInfo(cinemaName, city))
                .capacity(rowCount * seatsPerRow)
                .rows(rows)
                .build();
    }

    private static Showtime showtime(Movie movie, Hall hall, int daysAhead, LocalTime time, ShowFormat format) {
        Instant startsAt = LocalDateTime.of(LocalDate.now(ZoneOffset.UTC).plusDays(daysAhead), time)
                .toInstant(ZoneOffset.UTC);
        Instant endsAt = startsAt.plus(Duration.ofMinutes(movie.getDurationMinutes() + BUFFER_MINUTES));
        return Showtime.builder()
                .movieId(movie.getId())
                .hallId(hall.getId())
                .startsAt(startsAt)
                .endsAt(endsAt)
                .format(format)
                .language("en")
                .subtitles("da")
                .prices(PRICES)
                .currency("DKK")
                .status(ShowtimeStatus.SCHEDULED)
                .build();
    }
}
