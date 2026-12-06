package bioflix.catalog.migration;

import io.mongock.api.annotations.ChangeUnit;
import io.mongock.api.annotations.Execution;
import io.mongock.api.annotations.RollbackExecution;
import lombok.extern.slf4j.Slf4j;
import org.bson.Document;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.query.Query;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * A hall name is unique within a cinema ("Sal 1" can exist in two cinemas, not twice in one). The index makes
 * POST /halls safe to repeat: a second identical request is rejected instead of creating a duplicate hall.
 * <p>
 * If an existing database already contains duplicates, creating the index would fail and stop the service, so the
 * migration logs a warning and skips the index instead. HallService still refuses new duplicates.
 */
@Slf4j
@ChangeUnit(id = "unique-hall-name-per-cinema", order = "003", author = "teodora")
public class V003UniqueHallNamePerCinema {

    static final String INDEX_NAME = "cinema_hall_name";
    private static final String HALLS = "halls";

    @Execution
    public void execute(MongoTemplate mongo) {
        if (hasDuplicates(mongo)) {
            log.warn("halls contains the same hall name twice in one cinema - unique index {} NOT created. "
                    + "Rename or remove the duplicates and create the index by hand.", INDEX_NAME);
            return;
        }
        mongo.indexOps(HALLS).createIndex(new Index()
                .on("cinema.name", Sort.Direction.ASC)
                .on("name", Sort.Direction.ASC)
                .unique()
                .named(INDEX_NAME));
        log.info("Created unique index {} on halls (cinema.name, name)", INDEX_NAME);
    }

    @RollbackExecution
    public void rollback(MongoTemplate mongo) {
        try {
            mongo.indexOps(HALLS).dropIndex(INDEX_NAME);
        } catch (RuntimeException e) {
            log.info("Index {} was not there, nothing to roll back", INDEX_NAME);
        }
    }

    private boolean hasDuplicates(MongoTemplate mongo) {
        Query query = new Query();
        query.fields().include("name").include("cinema.name");
        List<Document> halls = mongo.find(query, Document.class, HALLS);
        Set<String> seen = new HashSet<>();
        for (Document hall : halls) {
            Document cinema = hall.get("cinema", Document.class);
            String key = (cinema == null ? null : cinema.getString("name")) + "|" + hall.getString("name");
            if (!seen.add(key)) {
                return true;
            }
        }
        return false;
    }
}
