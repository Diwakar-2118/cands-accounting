package com.fintech.qa.csa.configuration;

import com.fintech.qa.csa.audit.AuditService;
import com.fintech.qa.csa.config.PlatformConfig;
import com.fintech.qa.csa.config.PlatformConfig.CategoryMapping;
import com.fintech.qa.csa.config.PlatformConfigLoader;
import com.fintech.qa.csa.config.PlatformProperties;
import com.fintech.qa.csa.config.SecretCipher;
import com.fintech.qa.csa.execution.ExecutionStatus;
import com.fintech.qa.csa.source.ReadOnlyMongoGateway;
import com.fintech.qa.csa.source.ReadOnlyMongoGateway.Connected;
import com.mongodb.client.MongoClient;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Backs the single Configuration page: the read-only source MongoDB connection and the business mapping (YAML).
 * Everything here is stored in the application database only; the source C&S database is never written.
 * Passwords are never returned to the browser and are saved only encrypted (PLATFORM_SECRET_KEY).
 */
@Service
public class ConfigurationService {

    private static final Logger log = LoggerFactory.getLogger(ConfigurationService.class);
    static final String SETTINGS = "platform_settings";
    static final String VERSIONS = "platform_config_versions";
    /** Built-in roles that can write; a source user holding one of them is flagged (the brief asks for read-only). */
    static final Set<String> WRITE_ROLES = Set.of("readWrite", "readWriteAnyDatabase", "dbOwner", "dbAdmin",
            "dbAdminAnyDatabase", "userAdmin", "userAdminAnyDatabase", "root", "clusterAdmin", "restore", "__system");

    private final MongoTemplate app;
    private final PlatformConfigLoader loader;
    private final ReadOnlyMongoGateway gateway;
    private final PlatformProperties properties;
    private final AuditService audit;
    private final SecretCipher cipher = SecretCipher.fromEnvironment();
    private volatile String sourceOrigin;
    private volatile String sourceNote;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ActiveEnvironment active;

    public ConfigurationService(MongoTemplate app, PlatformConfigLoader loader, ReadOnlyMongoGateway gateway,
                                PlatformProperties properties, AuditService audit) {
        this.app = app;
        this.loader = loader;
        this.gateway = gateway;
        this.properties = properties;
        this.audit = audit;
    }

    public record SourceRequest(String uri, String database, String username, String password, String authSource) {
    }

    public record MappingRequest(String yaml, String comment) {
    }

    // ------------------------------------------------------------------------------------------------ startup

    @EventListener(ApplicationReadyEvent.class)
    @org.springframework.core.annotation.Order(0)
    public void restoreSavedConfiguration() {
        PlatformProperties.Source env = properties.getSource();
        boolean envSource = env.isUseApplicationClient() || (env.getUri() != null && !env.getUri().isBlank());
        sourceOrigin = envSource ? "environment variables" : null;
        if (!envSource) {
            Document saved = app.getCollection(SETTINGS).find(new Document("_id", "source")).first();
            if (saved != null) {
                try {
                    PlatformProperties.Source s = fromSaved(saved);
                    if (s.getUri() == null) {
                        sourceNote = "A source connection was saved without its secret (PLATFORM_SECRET_KEY was not set) – enter it again";
                    } else {
                        Connected c = ReadOnlyMongoGateway.connect(s, null);
                        gateway.reconnect(s, c);
                        sourceOrigin = "Configuration page (saved " + saved.getDate("savedAt").toInstant() + " by " + saved.getString("savedBy") + ")";
                    }
                } catch (RuntimeException e) {
                    sourceNote = e.getMessage();
                    log.warn("Saved source connection not restored: {}", e.getMessage());
                }
            }
        }
        if (!loader.fileConfigured()) {
            reloadMapping();
        }
    }

    // ------------------------------------------------------------------------------------------------ source

    public Map<String, Object> source() {
        PlatformProperties.Source s = gateway.settings();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("origin", gateway.isConfigured() ? (active != null && active.code() != null ? "Environment " + active.name() + " (" + active.code() + ")" : sourceOrigin) : null);
        out.put("environment", active == null ? null : active.code());
        out.put("note", sourceNote);
        out.put("uri", ReadOnlyMongoGateway.redact(s.getUri()));
        out.put("database", s.getDatabase());
        out.put("username", s.getUsername());
        out.put("authSource", s.getAuthSource());
        out.put("passwordSet", s.getPassword() != null && !s.getPassword().isEmpty());
        out.put("secretKeyConfigured", cipher != null);
        out.put("status", gateway.status());
        return out;
    }

    /** Connects with the given settings, pings, lists collections and checks the user's roles. Nothing is changed. */
    public Map<String, Object> testSource(SourceRequest req) {
        PlatformProperties.Source s = toSource(req);
        Connected c = ReadOnlyMongoGateway.connect(s, null);
        Map<String, Object> out = new LinkedHashMap<>();
        if (c.client() == null) {
            out.put("ok", false);
            out.put("problem", c.problem());
            return out;
        }
        try {
            out.putAll(probe(c.client(), s));
        } finally {
            if (c.owns()) c.client().close();
        }
        return out;
    }

    public Map<String, Object> applySource(SourceRequest req, String user) {
        refuseWhileRunning();
        PlatformProperties.Source s = toSource(req);
        Connected c = ReadOnlyMongoGateway.connect(s, null);
        if (c.client() == null) {
            return Map.of("ok", false, "problem", c.problem());
        }
        Map<String, Object> probe = probe(c.client(), s);
        if (!Boolean.TRUE.equals(probe.get("ok"))) {
            if (c.owns()) c.client().close();
            return probe;
        }
        gateway.reconnect(s, c);
        sourceOrigin = "Configuration page (applied " + Instant.now() + " by " + user + ")";
        sourceNote = null;
        Document doc = new Document("_id", "source").append("database", s.getDatabase()).append("username", s.getUsername())
                .append("authSource", s.getAuthSource()).append("savedBy", user).append("savedAt", new java.util.Date());
        boolean uriHasSecret = s.getUri() != null && s.getUri().contains("@");
        if (cipher != null) {
            doc.append("uriEnc", cipher.encrypt(s.getUri())).append("passwordEnc", cipher.encrypt(s.getPassword()));
        } else if (!uriHasSecret) {
            doc.append("uri", s.getUri());
            if (s.getPassword() != null && !s.getPassword().isEmpty()) {
                sourceNote = "Password kept in memory only – set PLATFORM_SECRET_KEY to keep it across restarts";
            }
        } else {
            sourceNote = "Connection string kept in memory only (it contains credentials) – set PLATFORM_SECRET_KEY to keep it";
        }
        app.getCollection(SETTINGS).replaceOne(new Document("_id", "source"), doc, new com.mongodb.client.model.ReplaceOptions().upsert(true));
        audit.record(user, "SOURCE_CONNECTION_APPLIED", s.getDatabase(),
                Map.of("uri", String.valueOf(ReadOnlyMongoGateway.redact(s.getUri())), "username", String.valueOf(s.getUsername())));
        Map<String, Object> out = new LinkedHashMap<>(probe);
        out.put("applied", true);
        out.put("source", source());
        return out;
    }

    private Map<String, Object> probe(MongoClient client, PlatformProperties.Source s) {
        Map<String, Object> out = new LinkedHashMap<>();
        List<String> warnings = new ArrayList<>();
        try {
            long start = System.nanoTime();
            var db = client.getDatabase(s.getDatabase());
            db.runCommand(new Document("ping", 1));
            out.put("latencyMs", (System.nanoTime() - start) / 1_000_000);
            List<String> names = db.listCollectionNames().into(new ArrayList<>());
            names.sort(String::compareTo);
            out.put("collectionCount", names.size());
            out.put("collections", names.size() > 300 ? names.subList(0, 300) : names);
            if (names.isEmpty()) warnings.add("Database '" + s.getDatabase() + "' has no collections visible to this user");
            List<String> roles = new ArrayList<>();
            try {
                Document status = db.runCommand(new Document("connectionStatus", 1));
                Object authInfo = status.get("authInfo");
                if (authInfo instanceof Document ai && ai.get("authenticatedUserRoles") instanceof List<?> rs) {
                    for (Object r : rs) {
                        if (r instanceof Document d) roles.add(d.getString("role") + "@" + d.getString("db"));
                    }
                }
            } catch (RuntimeException e) {
                warnings.add("Could not read the user's roles: " + e.getMessage());
            }
            out.put("roles", roles);
            boolean writable = roles.stream().anyMatch(r -> WRITE_ROLES.contains(r.substring(0, r.indexOf('@'))));
            if (writable) {
                warnings.add("This user has a role that can WRITE. The platform only reads, but the brief requires a read-only user – please use one");
            } else if (roles.isEmpty()) {
                warnings.add("No authenticated roles reported – cannot confirm the user is read-only");
            }
            out.put("readOnlyUser", !writable && !roles.isEmpty());
            out.put("ok", true);
        } catch (RuntimeException e) {
            out.put("ok", false);
            out.put("problem", e.getClass().getSimpleName() + ": " + ReadOnlyMongoGateway.redact(String.valueOf(e.getMessage())));
        }
        out.put("warnings", warnings);
        return out;
    }

    private PlatformProperties.Source toSource(SourceRequest req) {
        PlatformProperties.Source current = gateway.settings();
        PlatformProperties.Source s = new PlatformProperties.Source();
        s.setUri(blankToNull(req.uri()) != null ? req.uri().trim() : current.getUri());
        s.setDatabase(blankToNull(req.database()) == null ? null : req.database().trim());
        s.setUsername(blankToNull(req.username()));
        // An empty password field means "keep the current one" (it is never sent to the browser).
        s.setPassword(req.password() != null && !req.password().isEmpty() ? req.password()
                : (java.util.Objects.equals(s.getUsername(), current.getUsername()) ? current.getPassword() : null));
        s.setAuthSource(blankToNull(req.authSource()) == null ? "admin" : req.authSource().trim());
        s.setBatchSize(current.getBatchSize() > 0 ? current.getBatchSize() : 1000);
        s.setQueryTimeoutMs(current.getQueryTimeoutMs());
        s.setMaxPoolSize(current.getMaxPoolSize());
        return s;
    }

    private PlatformProperties.Source fromSaved(Document d) {
        PlatformProperties.Source s = new PlatformProperties.Source();
        s.setDatabase(d.getString("database"));
        s.setUsername(d.getString("username"));
        s.setAuthSource(d.getString("authSource") == null ? "admin" : d.getString("authSource"));
        if (d.containsKey("uriEnc")) {
            if (cipher == null) {
                throw new IllegalStateException("Saved source connection is encrypted but PLATFORM_SECRET_KEY is not set");
            }
            s.setUri(cipher.decrypt(d.getString("uriEnc")));
            s.setPassword(cipher.decrypt(d.getString("passwordEnc")));
        } else {
            s.setUri(d.getString("uri"));
        }
        PlatformProperties.Source env = properties.getSource();
        s.setBatchSize(env.getBatchSize());
        s.setQueryTimeoutMs(env.getQueryTimeoutMs());
        s.setMaxPoolSize(env.getMaxPoolSize());
        return s;
    }

    // ------------------------------------------------------------------------------------------------ mapping

    public Map<String, Object> mapping() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("yaml", loader.getRawYaml());
        out.put("origin", loader.getOrigin());
        out.put("loadError", loader.getLoadError());
        out.put("loadedAt", loader.getLoadedAt());
        out.put("editable", !loader.fileConfigured());
        out.put("summary", loader.getRawYaml() == null ? null : summary(loader.get()));
        List<Map<String, Object>> versions = new ArrayList<>();
        app.getCollection(VERSIONS).find().sort(new Document("version", -1)).limit(20)
                .projection(new Document("yaml", 0)).forEach(d -> {
                    Map<String, Object> v = new LinkedHashMap<>();
                    v.put("version", d.get("version"));
                    v.put("savedBy", d.getString("savedBy"));
                    v.put("savedAt", d.getDate("savedAt").toInstant());
                    v.put("comment", d.getString("comment"));
                    versions.add(v);
                });
        out.put("versions", versions);
        return out;
    }

    public Map<String, Object> validate(String yaml) {
        Map<String, Object> out = new LinkedHashMap<>();
        try {
            PlatformConfig c = PlatformConfigLoader.parse(new java.io.ByteArrayInputStream(nonNull(yaml).getBytes(StandardCharsets.UTF_8)));
            out.put("valid", true);
            out.put("summary", summary(c));
        } catch (IOException | RuntimeException e) {
            out.put("valid", false);
            out.put("error", e.getMessage());
        }
        return out;
    }

    public Map<String, Object> saveMapping(MappingRequest req, String user) {
        if (loader.fileConfigured()) {
            throw new IllegalStateException("The mapping comes from PLATFORM_CONFIG_FILE and cannot be changed here");
        }
        refuseWhileRunning();
        Map<String, Object> v = validate(req.yaml());
        if (!Boolean.TRUE.equals(v.get("valid"))) return v;
        Document last = app.getCollection(VERSIONS).find().sort(new Document("version", -1)).first();
        int version = last == null ? 1 : last.getInteger("version") + 1;
        app.getCollection(VERSIONS).insertOne(new Document("version", version).append("yaml", req.yaml())
                .append("savedBy", user).append("savedAt", new java.util.Date()).append("comment", blankToNull(req.comment())));
        try {
            loader.apply(req.yaml(), "Configuration page – version " + version);
        } catch (IOException e) {
            throw new IllegalStateException(e.getMessage(), e);
        }
        audit.record(user, "MAPPING_SAVED", "version " + version, Map.of("comment", String.valueOf(req.comment())));
        Map<String, Object> out = new LinkedHashMap<>(v);
        out.put("version", version);
        return out;
    }

    /** Re-applies the newest saved version (or the file, when PLATFORM_CONFIG_FILE is set). */
    public void reloadMapping() {
        if (loader.fileConfigured()) {
            loader.reload();
            return;
        }
        Document last = app.getCollection(VERSIONS).find().sort(new Document("version", -1)).first();
        if (last == null) {
            loader.reload();   // empty configuration: every module reports NOT_CONFIGURED
            return;
        }
        try {
            loader.apply(last.getString("yaml"), "Configuration page – version " + last.get("version"));
        } catch (IOException e) {
            log.error("Saved mapping version {} does not parse: {}", last.get("version"), e.getMessage());
            loader.reload();
        }
    }

    public String template() {
        try (InputStream in = new ClassPathResource("config-templates/cands-platform-config.template.yml").getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Template not packaged: " + e.getMessage(), e);
        }
    }

    /** Per category: configured or not, and how many fields are still placeholders. */
    static Map<String, Object> summary(PlatformConfig c) {
        List<Map<String, Object>> cats = new ArrayList<>();
        c.categories.forEach((name, m) -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("category", name);
            row.put("collection", CategoryMapping.isPlaceholder(m.collection) ? null : m.collection);
            row.put("configured", m.isConfigured());
            long fields = m.fields == null ? 0 : m.fields.size();
            long placeholders = m.fields == null ? 0 : m.fields.values().stream().filter(CategoryMapping::isPlaceholder).count();
            row.put("fields", fields);
            row.put("unmappedFields", placeholders);
            cats.add(row);
        });
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("label", c.label);
        out.put("businessTimezone", c.businessTimezone);
        out.put("categories", cats);
        out.put("ttCodeRules", c.ttCodeMaster == null ? 0 : c.ttCodeMaster.size());
        out.put("schemeGroupsConfigured", c.transactionView != null && c.transactionView.isConfigured());
        return out;
    }

    private void refuseWhileRunning() {
        long running = app.getCollection("executions").countDocuments(new Document("status", ExecutionStatus.RUNNING.name()));
        if (running > 0) {
            throw new IllegalStateException("A validation is running – wait for it to finish before changing the configuration");
        }
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    private static String nonNull(String s) {
        return s == null ? "" : s;
    }
}
