package bioflix.catalog.migration;

import bioflix.catalog.entity.Hall;
import bioflix.catalog.entity.Movie;
import bioflix.catalog.entity.Showtime;
import bioflix.catalog.entity.ShowtimeStatus;
import io.mongock.api.annotations.ChangeUnit;
import io.mongock.api.annotations.Execution;
import io.mongock.api.annotations.RollbackExecution;
import lombok.extern.slf4j.Slf4j;
import org.bson.types.ObjectId;
import org.springframework.core.env.Environment;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;

/**
 * Tops up the demo showtimes on every start (runAlways), so the demo always has showtimes in the next 3 days.
 * V002 only seeds an empty database once; without this, all demo showtimes are in the past 3 days later.
 * <ul>
 *   <li>Does nothing when app.seed-data is false, or when the demo movies or halls are gone (e.g. deleted by an admin).</li>
 *   <li>Only adds: nothing is deleted or changed, so existing showtimes and the bookings that point to them stay valid.</li>
 *   <li>A showtime is skipped when its hall already has a scheduled showtime in that time window (same rule as
 *       ShowtimeRepository.findOverlapping), so running it again creates nothing twice and never double-books a hall.</li>
 * </ul>
 */
@Slf4j
@ChangeUnit(id = "refresh-demo-showtimes", order = "004", author = "teodora", runAlways = true)
public class V004RefreshDemoShowtimes {

    @Execution
    public void execute(MongoTemplate mongo, Environment environment) {
        if (Boolean.FALSE.equals(environment.getProperty(V002SeedDemoData.SEED_PROPERTY, Boolean.class, true))) {
            log.info("Demo showtimes not refreshed: {} is false", V002SeedDemoData.SEED_PROPERTY);
            return;
        }
        Movie lighthouse = activeMovie(mongo, V002SeedDemoData.LIGHTHOUSE_SLUG);
        Movie neon = activeMovie(mongo, V002SeedDemoData.NEON_SLUG);
        Hall sal1 = demoHall(mongo, V002SeedDemoData.SAL_1);
        Hall sal2 = demoHall(mongo, V002SeedDemoData.SAL_2);
        if (lighthouse == null || neon == null || sal1 == null || sal2 == null) {
            log.info("Demo showtimes not refreshed: the demo movies or halls are not in the catalog");
            return;
        }

        int created = 0;
        for (Showtime showtime : V002SeedDemoData.demoShowtimes(lighthouse, sal1, neon, sal2)) {
            if (!hallIsBusy(mongo, showtime)) {
                mongo.save(showtime);
                created++;
            }
        }
        log.info("Demo showtimes refreshed: {} created", created);
    }

    /** Nothing to undo: the showtimes it adds are ordinary showtimes. */
    @RollbackExecution
    public void rollback(MongoTemplate mongo) {
        // intentionally empty
    }

    private static Movie activeMovie(MongoTemplate mongo, String slug) {
        Movie movie = mongo.findOne(Query.query(Criteria.where("slug").is(slug)), Movie.class);
        return movie != null && !movie.isDeleted() ? movie : null;
    }

    private static Hall demoHall(MongoTemplate mongo, String name) {
        return mongo.findOne(Query.query(Criteria.where("name").is(name)
                .and("cinema.name").is(V002SeedDemoData.CINEMA)), Hall.class);
    }

    private static boolean hallIsBusy(MongoTemplate mongo, Showtime showtime) {
        return mongo.exists(Query.query(Criteria.where("hallId").is(new ObjectId(showtime.getHallId()))
                .and("status").is(ShowtimeStatus.SCHEDULED)
                .and("startsAt").lt(showtime.getEndsAt())
                .and("endsAt").gt(showtime.getStartsAt())), Showtime.class);
    }
}
