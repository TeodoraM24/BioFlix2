package bioflix.ticket.migration;

import com.mongodb.client.MongoClient;
import io.mongock.driver.mongodb.sync.v4.driver.MongoSync4Driver;
import io.mongock.runner.standalone.MongockStandalone;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Component;

/**
 * Database versioning with Mongock: runs the change units in this package that haven't run yet, in order,
 * and records them in the mongockChangeLog collection (mongockLock guards against two pods migrating at once).
 * <p>
 * Runs while the application context starts – before the RabbitMQ listeners begin consuming.
 * Uses the standalone runner on the plain MongoDB driver because Mongock's Spring integration targets Spring Boot 3.
 */
@Component
public class MongoMigrations implements InitializingBean {

    private final MongoClient mongoClient;
    private final String databaseName;

    public MongoMigrations(MongoClient mongoClient, MongoTemplate mongoTemplate) {
        this.mongoClient = mongoClient;
        this.databaseName = mongoTemplate.getDb().getName();
    }

    @Override
    public void afterPropertiesSet() {
        MongoSync4Driver driver = MongoSync4Driver.withDefaultLock(mongoClient, databaseName);
        MongockStandalone.builder()
                .setDriver(driver)
                .addMigrationScanPackage(MongoMigrations.class.getPackageName())
                .setTransactionEnabled(false)   // a single MongoDB server has no multi-document transactions
                .buildRunner()
                .execute();
    }
}
