package bioflix.catalog.migration;

import io.mongock.api.annotations.ChangeUnit;
import io.mongock.api.annotations.Execution;
import io.mongock.api.annotations.RollbackExecution;
import lombok.extern.slf4j.Slf4j;
import org.bson.Document;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.index.IndexInfo;
import org.springframework.data.mongodb.core.index.IndexOperations;

import java.util.List;
import java.util.Map;

/**
 * Creates the Catalog indexes explicitly (instead of relying on auto-index-creation).
 * An index is only created if no index with the same keys exists yet, so the migration
 * is safe on a database where Spring Data already created them.
 */
@Slf4j
@ChangeUnit(id = "create-indexes", order = "001", author = "teodora")
public class V001CreateIndexes {

    @Execution
    public void execute(MongoTemplate mongo) {
        ensure(mongo, "movies",
                new Index().on("slug", Sort.Direction.ASC).unique().named("slug"));
        ensure(mongo, "movies",
                new Index().on("status", Sort.Direction.ASC)
                        .on("releaseDate", Sort.Direction.DESC).named("status_release"));
        ensure(mongo, "showtimes",
                new Index().on("movieId", Sort.Direction.ASC)
                        .on("startsAt", Sort.Direction.ASC).named("movie_start"));
        ensure(mongo, "showtimes",
                new Index().on("hallId", Sort.Direction.ASC)
                        .on("startsAt", Sort.Direction.ASC).named("hall_start"));
    }

    @RollbackExecution
    public void rollback(MongoTemplate mongo) {
        // Indexes are harmless to keep; nothing to undo.
    }

    private void ensure(MongoTemplate mongo, String collection, Index index) {
        IndexOperations ops = mongo.indexOps(collection);
        Document wanted = index.getIndexKeys();
        for (IndexInfo existing : ops.getIndexInfo()) {
            if (sameKeys(existing, wanted)) {
                log.info("Index on {} {} already exists, skipping", collection, wanted.toJson());
                return;
            }
        }
        ops.createIndex(index);
        log.info("Created index on {} {}", collection, wanted.toJson());
    }

    private boolean sameKeys(IndexInfo existing, Document wanted) {
        List<org.springframework.data.mongodb.core.index.IndexField> fields = existing.getIndexFields();
        if (fields.size() != wanted.size()) {
            return false;
        }
        int i = 0;
        for (Map.Entry<String, Object> entry : wanted.entrySet()) {
            String key = entry.getKey();
            var field = fields.get(i++);
            int wantedDirection = ((Number) entry.getValue()).intValue();
            Sort.Direction actual = field.getDirection();
            if (!field.getKey().equals(key) || actual == null
                    || (actual == Sort.Direction.ASC ? 1 : -1) != wantedDirection) {
                return false;
            }
        }
        return true;
    }
}
