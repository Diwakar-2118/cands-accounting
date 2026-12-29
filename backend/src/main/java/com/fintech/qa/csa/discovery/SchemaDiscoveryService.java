package com.fintech.qa.csa.discovery;

import com.fintech.qa.csa.config.PlatformConfig;
import com.fintech.qa.csa.config.PlatformConfigLoader;
import com.fintech.qa.csa.core.Masking;
import com.fintech.qa.csa.source.ReadOnlyMongoGateway;
import org.bson.Document;
import org.bson.types.Binary;
import org.bson.types.Decimal128;
import org.bson.types.ObjectId;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Discovers the real structure of the source database: collections, estimated counts, sampled field paths with BSON
 * type distribution and presence ratio (nested documents and arrays included), and indexes. Read-only.
 */
@Service
public class SchemaDiscoveryService {

    private final ReadOnlyMongoGateway gateway;
    private final MongoTemplate app;
    private final PlatformConfigLoader config;

    public SchemaDiscoveryService(ReadOnlyMongoGateway gateway, MongoTemplate app, PlatformConfigLoader config) {
        this.gateway = gateway;
        this.app = app;
        this.config = config;
    }

    public Map<String, Object> discover(int sampleSize, boolean persist) {
        return discover(sampleSize, persist, null);
    }

    /** Discovery of another database on the same server (collections are named database::collection). */
    public Map<String, Object> discover(int sampleSize, boolean persist, String database) {
        return discover(sampleSize, persist, database, List.of());
    }

    /** As above, limited to the named collections when {@code only} is not empty. */
    public Map<String, Object> discover(int sampleSize, boolean persist, String database, List<String> only) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("discoveredAt", Instant.now().toString());
        out.put("source", gateway.status());
        if (!gateway.isConfigured()) {
            out.put("collections", List.of());
            return out;
        }
        List<Map<String, Object>> collections = new ArrayList<>();
        boolean other = database != null && !database.isBlank() && !database.equals(gateway.status().database());
        for (String name : gateway.listCollectionNames(database).stream().sorted().toList()) {
            if (name.startsWith("system.")) continue;
            if (only != null && !only.isEmpty() && !only.contains(name)) continue;
            collections.add(describe(other ? database + ReadOnlyMongoGateway.DB_SEPARATOR + name : name, sampleSize));
        }
        if (other) out.put("database", database);
        out.put("collections", collections);
        out.put("mappingCheck", mappingCheck(collections));
        if (persist) {
            try {
                app.getCollection("discovery_snapshots").insertOne(new Document(out).append("source", gateway.status().database()));
            } catch (RuntimeException e) {   // e.g. a snapshot over the 16 MB document limit: still return the result
                org.slf4j.LoggerFactory.getLogger(SchemaDiscoveryService.class)
                        .warn("Discovery snapshot not saved: {}", e.getClass().getSimpleName());
                out.put("snapshotSaved", false);
            }
        }
        return out;
    }

    Map<String, Object> describe(String collection, int sampleSize) {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("name", collection);
        try {
            c.put("estimatedCount", gateway.estimatedCount(collection));
            List<Document> sample = gateway.aggregate(collection, List.of(new Document("$sample", new Document("size", sampleSize))));
            Map<String, FieldStats> fields = new TreeMap<>();
            for (Document d : sample) {
                walk("", d, fields);
            }
            List<Map<String, Object>> fieldList = new ArrayList<>();
            fields.forEach((path, s) -> {
                Map<String, Object> f = new LinkedHashMap<>();
                f.put("path", path);
                f.put("types", s.types);
                f.put("presence", sample.isEmpty() ? 0 : (double) s.present / sample.size());
                f.put("example", s.example);
                fieldList.add(f);
            });
            c.put("sampled", sample.size());
            c.put("fields", fieldList);
            List<Map<String, Object>> idx = new ArrayList<>();
            for (Document i : gateway.listIndexes(collection)) {
                idx.add(Map.of("name", String.valueOf(i.get("name")), "key", i.get("key", Document.class)));
            }
            c.put("indexes", idx);
        } catch (RuntimeException e) {
            c.put("error", e.getMessage());
        }
        return c;
    }

    private static final class FieldStats {
        final Map<String, Integer> types = new TreeMap<>();
        int present;
        Object example;
    }

    private static void walk(String prefix, Map<String, Object> doc, Map<String, FieldStats> fields) {
        for (Map.Entry<String, Object> e : doc.entrySet()) {
            String path = prefix.isEmpty() ? e.getKey() : prefix + "." + e.getKey();
            Object v = e.getValue();
            FieldStats s = fields.computeIfAbsent(path, k -> new FieldStats());
            s.present++;
            s.types.merge(typeOf(v), 1, Integer::sum);
            if (s.example == null && !(v instanceof Map) && !(v instanceof List)) {
                s.example = Masking.isSensitiveKey(e.getKey()) ? "***" : exampleOf(v);
            }
            if (v instanceof Map<?, ?> m) {
                @SuppressWarnings("unchecked") Map<String, Object> sub = (Map<String, Object>) m;
                walk(path, sub, fields);
            } else if (v instanceof List<?> list) {
                for (Object item : list) {
                    if (item instanceof Map<?, ?> m) {
                        @SuppressWarnings("unchecked") Map<String, Object> sub = (Map<String, Object>) m;
                        walk(path + "[]", sub, fields);
                    }
                }
            }
        }
    }

    private static Object exampleOf(Object v) {
        if (v == null) return null;
        String s = v instanceof Date d ? d.toInstant().toString() : v.toString();
        s = Masking.maskPan(s);
        return s.length() > 40 ? s.substring(0, 40) + "…" : s;
    }

    static String typeOf(Object v) {
        if (v == null) return "null";
        if (v instanceof String) return "string";
        if (v instanceof Integer) return "int";
        if (v instanceof Long) return "long";
        if (v instanceof Double) return "double";
        if (v instanceof Decimal128) return "decimal";
        if (v instanceof Boolean) return "bool";
        if (v instanceof Date) return "date";
        if (v instanceof ObjectId) return "objectId";
        if (v instanceof Map) return "object";
        if (v instanceof List) return "array";
        if (v instanceof Binary) return "binData";
        return v.getClass().getSimpleName();
    }

    /** Checks configured mappings against discovered collections, field paths and date indexes. */
    private List<Map<String, Object>> mappingCheck(List<Map<String, Object>> collections) {
        List<Map<String, Object>> out = new ArrayList<>();
        Map<String, Map<String, Object>> byName = new LinkedHashMap<>();
        collections.forEach(c -> byName.put((String) c.get("name"), c));
        config.get().categories.forEach((logical, m) -> {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("category", logical);
            r.put("collection", m.collection);
            Map<String, Object> c = m.collection == null ? null : byName.get(m.collection);
            r.put("collectionExists", c != null);
            if (c != null) {
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> fields = (List<Map<String, Object>>) c.getOrDefault("fields", List.of());
                List<String> paths = fields.stream().map(f -> (String) f.get("path")).toList();
                List<String> unknown = new ArrayList<>();
                m.fields.forEach((lf, p) -> {
                    if (!paths.contains(p)) unknown.add(lf + " -> " + p);
                });
                r.put("mappedPathsNotSeenInSample", unknown);
                r.put("hasBusinessDateIndex", hasIndexOn(c, m));
            }
            out.add(r);
        });
        return out;
    }

    @SuppressWarnings("unchecked")
    private static boolean hasIndexOn(Map<String, Object> c, PlatformConfig.CategoryMapping m) {
        if (m.businessDateField == null) return false;
        List<Map<String, Object>> idx = (List<Map<String, Object>>) c.getOrDefault("indexes", List.of());
        return idx.stream().anyMatch(i -> {
            Document key = (Document) i.get("key");
            return key != null && !key.isEmpty() && key.keySet().iterator().next().equals(m.businessDateField);
        });
    }
}
