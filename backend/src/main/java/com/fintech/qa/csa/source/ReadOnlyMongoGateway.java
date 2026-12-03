package com.fintech.qa.csa.source;

import com.fintech.qa.csa.config.PlatformProperties;
import com.mongodb.ConnectionString;
import com.mongodb.MongoClientSettings;
import com.mongodb.MongoCredential;
import com.mongodb.ReadPreference;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoCursor;
import com.mongodb.client.MongoDatabase;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import jakarta.annotation.PreDestroy;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * The only path to C&S business data. Exposes read operations only: find, count, aggregate, listCollections,
 * listIndexes. Aggregation pipelines containing write stages are rejected before they reach the server.
 * The MongoDB user itself must also be granted a read-only role (defence in depth).
 */
@Component
public class ReadOnlyMongoGateway {

    private static final Logger log = LoggerFactory.getLogger(ReadOnlyMongoGateway.class);
    static final Set<String> FORBIDDEN_STAGES = Set.of("$out", "$merge");

    private volatile PlatformProperties.Source cfg;
    private volatile MongoClient client;
    private volatile boolean ownsClient;
    private volatile String configurationProblem;
    private final Deque<QueryFailure> recentFailures = new ArrayDeque<>();

    public record QueryFailure(Instant at, String collection, String operation, String message) {
    }

    public record SourceStatus(boolean configured, boolean reachable, String database, String redactedUri,
                               Long latencyMs, String problem) {
    }

    @org.springframework.beans.factory.annotation.Autowired
    public ReadOnlyMongoGateway(PlatformProperties properties, ObjectProvider<MongoClient> applicationClient) {
        Connected c = connect(properties.getSource(), applicationClient);
        this.cfg = properties.getSource();
        this.client = c.client();
        this.ownsClient = c.owns();
        this.configurationProblem = c.problem();
        if (c.problem() != null) {
            log.warn("Source MongoDB not configured: {}", c.problem());
        }
    }

    /** Result of building a client from settings: client (or null) and the reason it could not be built. */
    public record Connected(MongoClient client, boolean owns, String problem) {
    }

    /** Builds a client for the given settings without touching the live connection. */
    public static Connected connect(PlatformProperties.Source cfg, ObjectProvider<MongoClient> applicationClient) {
        if (cfg.getDatabase() == null || cfg.getDatabase().isBlank()) {
            return new Connected(null, false, "Source database name (MONGODB_DATABASE) is not set");
        }
        if (cfg.isUseApplicationClient()) {
            MongoClient c = applicationClient == null ? null : applicationClient.getIfAvailable();
            return c == null ? new Connected(null, false, "use-application-client is set but no application MongoClient exists")
                    : new Connected(c, false, null);
        }
        if (cfg.getUri() == null || cfg.getUri().isBlank()) {
            return new Connected(null, false, "Source connection string (MONGODB_URI) is not set");
        }
        try {
            MongoClientSettings.Builder b = MongoClientSettings.builder()
                    .applyConnectionString(new ConnectionString(cfg.getUri()))
                    .readPreference(ReadPreference.secondaryPreferred())
                    .applyToConnectionPoolSettings(p -> p.maxSize(cfg.getMaxPoolSize()))
                    .applyToSocketSettings(s -> s.readTimeout((int) cfg.getQueryTimeoutMs() + 5_000, TimeUnit.MILLISECONDS))
                    .applyToClusterSettings(s -> s.serverSelectionTimeout(10, TimeUnit.SECONDS));
            if (cfg.getUsername() != null && !cfg.getUsername().isBlank()) {
                b.credential(MongoCredential.createCredential(cfg.getUsername(), cfg.getAuthSource(),
                        cfg.getPassword() == null ? new char[0] : cfg.getPassword().toCharArray()));
            }
            return new Connected(MongoClients.create(b.build()), true, null);
        } catch (RuntimeException e) {
            return new Connected(null, false, "Invalid source MongoDB configuration: " + e.getClass().getSimpleName()
                    + (e.getMessage() == null ? "" : " – " + redact(e.getMessage())));
        }
    }

    /**
     * Replaces the live source connection (from the Configuration page). The caller must make sure no execution is
     * running. The previous client is closed after the swap.
     */
    public synchronized void reconnect(PlatformProperties.Source newCfg, Connected c) {
        MongoClient old = ownsClient ? client : null;
        this.cfg = newCfg;
        this.client = c.client();
        this.ownsClient = c.owns();
        this.configurationProblem = c.problem();
        if (old != null && old != c.client()) {
            try {
                old.close();
            } catch (RuntimeException e) {
                log.warn("Closing previous source client failed: {}", e.getMessage());
            }
        }
        log.info("Source MongoDB connection replaced: database={} uri={}", newCfg.getDatabase(), redact(newCfg.getUri()));
    }

    public PlatformProperties.Source settings() {
        return cfg;
    }

    /** Test constructor. */
    public ReadOnlyMongoGateway(MongoClient client, String database, int batchSize) {
        this.cfg = new PlatformProperties.Source();
        cfg.setDatabase(database);
        cfg.setBatchSize(batchSize);
        this.client = client;
        this.ownsClient = false;
        this.configurationProblem = null;
    }

    @PreDestroy
    void close() {
        if (ownsClient && client != null) {
            client.close();
        }
    }

    public boolean isConfigured() {
        return client != null && configurationProblem == null;
    }

    public String getConfigurationProblem() {
        return configurationProblem;
    }

    public SourceStatus status() {
        String redacted = redact(cfg.getUri());
        if (!isConfigured()) {
            return new SourceStatus(false, false, cfg.getDatabase(), redacted, null, configurationProblem);
        }
        long start = System.nanoTime();
        try {
            db().runCommand(new Document("ping", 1));
            return new SourceStatus(true, true, cfg.getDatabase(), redacted, (System.nanoTime() - start) / 1_000_000, null);
        } catch (RuntimeException e) {
            return new SourceStatus(true, false, cfg.getDatabase(), redacted, null, e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    public static String redact(String uri) {
        if (uri == null) {
            return null;
        }
        return uri.replaceAll("//[^@/]*@", "//***:***@");
    }

    private MongoDatabase db() {
        if (!isConfigured()) {
            throw new SourceNotConfiguredException(configurationProblem);
        }
        return client.getDatabase(cfg.getDatabase());
    }

    private MongoCollection<Document> coll(String name) {
        return db().getCollection(name);
    }

    public int batchSize() {
        return cfg.getBatchSize();
    }

    public List<String> listCollectionNames() {
        return guarded(null, "listCollections", () -> db().listCollectionNames().into(new ArrayList<>()));
    }

    public long estimatedCount(String collection) {
        return guarded(collection, "estimatedCount", () -> coll(collection).estimatedDocumentCount());
    }

    public long count(String collection, Document filter) {
        return guarded(collection, "count", () -> coll(collection).countDocuments(filter,
                new com.mongodb.client.model.CountOptions().maxTime(cfg.getQueryTimeoutMs(), TimeUnit.MILLISECONDS)));
    }

    public List<Document> find(String collection, Document filter, int limit) {
        return guarded(collection, "find", () -> coll(collection).find(filter).limit(limit)
                .maxTime(cfg.getQueryTimeoutMs(), TimeUnit.MILLISECONDS).into(new ArrayList<>()));
    }

    /**
     * Streams all matching documents in _id order using keyset pagination (no skip), so no record is silently lost
     * between pages. Returns the number of documents delivered.
     */
    public long streamById(String collection, Document filter, String idField, Consumer<Document> consumer) {
        String id = idField == null ? "_id" : idField;
        return guarded(collection, "streamById", () -> {
            long delivered = 0;
            Object lastId = null;
            while (true) {
                Document pageFilter = lastId == null ? filter
                        : new Document("$and", List.of(filter, new Document(id, new Document("$gt", lastId))));
                int inPage = 0;
                try (MongoCursor<Document> cursor = coll(collection).find(pageFilter)
                        .sort(new Document(id, 1)).limit(cfg.getBatchSize())
                        .maxTime(cfg.getQueryTimeoutMs(), TimeUnit.MILLISECONDS).iterator()) {
                    while (cursor.hasNext()) {
                        Document d = cursor.next();
                        lastId = d.get(id);
                        consumer.accept(d);
                        delivered++;
                        inPage++;
                    }
                }
                if (inPage < cfg.getBatchSize()) {
                    return delivered;
                }
            }
        });
    }

    public List<Document> aggregate(String collection, List<Document> pipeline) {
        assertReadOnly(pipeline);
        return guarded(collection, "aggregate", () -> coll(collection).aggregate(pipeline)
                .maxTime(cfg.getQueryTimeoutMs(), TimeUnit.MILLISECONDS).allowDiskUse(true).into(new ArrayList<>()));
    }

    public List<Document> listIndexes(String collection) {
        return guarded(collection, "listIndexes", () -> coll(collection).listIndexes().into(new ArrayList<>()));
    }

    /** Rejects any pipeline (including nested $lookup / $facet / $unionWith pipelines) containing a write stage. */
    public static void assertReadOnly(Object pipelinePart) {
        if (pipelinePart instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> e : map.entrySet()) {
                if (FORBIDDEN_STAGES.contains(String.valueOf(e.getKey()))) {
                    throw new IllegalArgumentException("Write stage " + e.getKey() + " is not allowed on the read-only source");
                }
                assertReadOnly(e.getValue());
            }
        } else if (pipelinePart instanceof Collection<?> c) {
            c.forEach(ReadOnlyMongoGateway::assertReadOnly);
        }
    }

    public List<QueryFailure> recentFailures() {
        synchronized (recentFailures) {
            return new ArrayList<>(recentFailures);
        }
    }

    private <T> T guarded(String collection, String op, java.util.function.Supplier<T> action) {
        try {
            return action.get();
        } catch (SourceNotConfiguredException e) {
            throw e;
        } catch (RuntimeException e) {
            synchronized (recentFailures) {
                recentFailures.addFirst(new QueryFailure(Instant.now(), collection, op,
                        e.getClass().getSimpleName() + ": " + e.getMessage()));
                while (recentFailures.size() > 50) {
                    recentFailures.removeLast();
                }
            }
            throw new SourceQueryException(collection, op, e);
        }
    }

    public static class SourceNotConfiguredException extends RuntimeException {
        public SourceNotConfiguredException(String msg) {
            super(msg);
        }
    }

    public static class SourceQueryException extends RuntimeException {
        public SourceQueryException(String collection, String op, Throwable cause) {
            super(op + " on " + collection + " failed: " + cause.getMessage(), cause);
        }
    }
}
