package com.fintech.qa.csa.configuration;

import com.fintech.qa.csa.audit.AuditService;
import com.fintech.qa.csa.config.PlatformProperties;
import com.fintech.qa.csa.config.SecretCipher;
import com.fintech.qa.csa.execution.ExecutionService;
import com.fintech.qa.csa.source.ReadOnlyMongoGateway;
import com.fintech.qa.csa.source.ReadOnlyMongoGateway.Connected;
import com.mongodb.ConnectionString;
import com.mongodb.client.MongoClient;
import com.mongodb.client.model.ReplaceOptions;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Named environments (QA, UAT, …): each has its own read-only source MongoDB connection (with optional TLS CA and
 * client certificate files), its application URLs and its live-sync setting. One environment is active at a time;
 * the platform reads from it and tags every execution with it. Secrets are stored only encrypted
 * (PLATFORM_SECRET_KEY) and are never returned to the browser.
 */
@Service
public class EnvironmentService {

    private static final Logger log = LoggerFactory.getLogger(EnvironmentService.class);
    static final String ENVIRONMENTS = "platform_environments";
    static final String SETTINGS = "platform_settings";
    private static final Pattern CODE = Pattern.compile("[A-Z0-9_-]{1,20}");
    static final Set<String> WRITE_ROLES = Set.of("readWrite", "readWriteAnyDatabase", "dbOwner", "dbAdmin",
            "dbAdminAnyDatabase", "userAdmin", "userAdminAnyDatabase", "root", "clusterAdmin", "restore", "__system");

    private final MongoTemplate app;
    private final ReadOnlyMongoGateway gateway;
    private final PlatformProperties properties;
    private final ActiveEnvironment active;
    private final AuditService audit;
    private final ExecutionService executions;
    private final SecretCipher cipher = SecretCipher.fromEnvironment();

    public EnvironmentService(MongoTemplate app, ReadOnlyMongoGateway gateway, PlatformProperties properties,
                              ActiveEnvironment active, AuditService audit, ExecutionService executions) {
        this.app = app;
        this.gateway = gateway;
        this.properties = properties;
        this.active = active;
        this.audit = audit;
        this.executions = executions;
    }

    public record UrlEntry(String label, String url) {
    }

    public record EnvRequest(String name, String uri, String database, String username, String password, String authSource,
                             String caFile, String clientCertificateKeyFile, List<UrlEntry> urls,
                             Boolean liveSync, Integer liveSyncMinutes, Integer order,
                             String apiUamUrl, String apiCandsUrl, String apiUsername, String apiPassword,
                             List<SchemeGroup> schemeGroups, String apiAcqUrl, String apiSwitchUrl) {
    }

    /** A dashboard scheme group: label + the exact schemeCode values returned by the C&S API. */
    public record SchemeGroup(String group, String values) {
    }

    /** C&S application API access of one environment (password decrypted, server side only). */
    public record ApiSettings(String code, String uamUrl, String candsUrl, String username, String password,
                              List<SchemeGroup> schemeGroups, int cacheMinutes, String acqUrl, String switchUrl) {
        public boolean configured() {
            return uamUrl != null && candsUrl != null && username != null && password != null;
        }
    }

    /** Default groups – the scheme codes seen in UAT; RuPay / BNPL are added once their codes are known. */
    static final List<SchemeGroup> DEFAULT_GROUPS = List.of(new SchemeGroup("Card schemes", "VISA, MC"),
            new SchemeGroup("RuPay", ""), new SchemeGroup("UPI", "UPI_NPCI"), new SchemeGroup("EMI", "EMI"),
            new SchemeGroup("BNPL", ""), new SchemeGroup("Wallets", "WALLET"), new SchemeGroup("Netbanking", "NETBANKING"),
            new SchemeGroup("Not applicable (NA)", "NA"));

    /** Live-sync settings of the active environment (null when no environment is active). */
    public record LiveSync(String code, boolean enabled, int intervalMinutes) {
    }

    // ------------------------------------------------------------------------------------------------ read

    /** For every signed-in user: the selector in the top bar. No connection details. */
    public Map<String, Object> list() {
        List<Map<String, Object>> envs = new ArrayList<>();
        all().forEach(d -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("code", d.getString("_id"));
            m.put("name", d.getString("name"));
            m.put("active", Objects.equals(d.getString("_id"), active.code()));
            m.put("sourceConfigured", d.containsKey("uriEnc") || d.containsKey("uri"));
            m.put("liveSync", Boolean.TRUE.equals(d.getBoolean("liveSync")));
            m.put("liveSyncMinutes", d.getInteger("liveSyncMinutes", 15));
            m.put("urls", d.getList("urls", Document.class, List.of()).stream()
                    .map(u -> Map.of("label", String.valueOf(u.getString("label")), "url", String.valueOf(u.getString("url")))).toList());
            envs.add(m);
        });
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("environments", envs);
        out.put("active", active.code());
        out.put("activeName", active.name());
        out.put("source", gateway.status());
        return out;
    }

    /** For the Configuration page (ADMIN). Connection string redacted, password never returned. */
    public Map<String, Object> detail(String code) {
        Document d = find(code);
        if (d == null) throw new IllegalArgumentException("Unknown environment " + code);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", d.getString("_id"));
        m.put("name", d.getString("name"));
        m.put("order", d.getInteger("order", 0));
        String uri = uriOf(d);
        m.put("uri", ReadOnlyMongoGateway.redact(uri));
        m.put("uriSet", uri != null);
        m.put("database", d.getString("database"));
        m.put("username", d.getString("username"));
        m.put("passwordSet", d.containsKey("passwordEnc"));
        m.put("authSource", d.getString("authSource"));
        m.put("caFile", d.getString("caFile"));
        m.put("clientCertificateKeyFile", d.getString("clientCertificateKeyFile"));
        m.put("urls", d.getList("urls", Document.class, List.of()));
        m.put("liveSync", Boolean.TRUE.equals(d.getBoolean("liveSync")));
        m.put("liveSyncMinutes", d.getInteger("liveSyncMinutes", 15));
        m.put("active", Objects.equals(code, active.code()));
        m.put("updatedBy", d.getString("updatedBy"));
        m.put("updatedAt", d.getDate("updatedAt") == null ? null : d.getDate("updatedAt").toInstant());
        m.put("apiUamUrl", d.getString("apiUamUrl"));
        m.put("apiCandsUrl", d.getString("apiCandsUrl"));
        m.put("apiAcqUrl", d.getString("apiAcqUrl"));
        m.put("apiSwitchUrl", d.getString("apiSwitchUrl"));
        m.put("apiUsername", d.getString("apiUsername"));
        m.put("apiPasswordSet", d.containsKey("apiPasswordEnc"));
        m.put("schemeGroups", groupsOf(d));
        m.put("secretKeyConfigured", cipher != null);
        return m;
    }

    /** API settings of the active environment, or null when no environment is active. */
    public ApiSettings apiSettings() {
        Document d = find(active.code());
        if (d == null) return null;
        String pw = d.containsKey("apiPasswordEnc") && cipher != null ? cipher.decrypt(d.getString("apiPasswordEnc")) : null;
        return new ApiSettings(d.getString("_id"), d.getString("apiUamUrl"), d.getString("apiCandsUrl"), d.getString("apiUsername"),
                pw, groupsOf(d), Math.max(1, d.getInteger("liveSyncMinutes", 15)), d.getString("apiAcqUrl"), d.getString("apiSwitchUrl"));
    }

    private static List<SchemeGroup> groupsOf(Document d) {
        List<Document> gs = d.getList("schemeGroups", Document.class);
        if (gs == null) return DEFAULT_GROUPS;
        return gs.stream().map(g -> new SchemeGroup(g.getString("group"), g.getString("values"))).toList();
    }

    private static String webAddress(String v) {
        if (blank(v)) return null;
        String u = v.trim().replaceAll("/+$", "");
        if (!u.matches("(?i)https?://[^\\s/]+(/\\S*)?")) throw new IllegalArgumentException("Not a web address: " + v);
        return u;
    }

    public LiveSync liveSync() {
        String code = active.code();
        if (code == null) return null;
        Document d = find(code);
        if (d == null) return null;
        return new LiveSync(code, Boolean.TRUE.equals(d.getBoolean("liveSync")), Math.max(1, d.getInteger("liveSyncMinutes", 15)));
    }

    // ------------------------------------------------------------------------------------------------ write

    public Map<String, Object> save(String rawCode, EnvRequest req, String user) {
        String code = normalise(rawCode);
        rejectMaskedPassword(req);
        Document d = find(code);
        boolean isNew = d == null;
        if (isNew) d = new Document("_id", code);
        d.put("name", blank(req.name()) ? code : req.name().trim());
        if (req.order() != null) d.put("order", req.order());
        if (!blank(req.uri())) putSecret(d, "uri", req.uri().trim());
        if (req.database() != null) d.put("database", blankToNull(req.database()));
        if (req.username() != null) {
            if (!Objects.equals(blankToNull(req.username()), d.getString("username"))) d.remove("passwordEnc");
            d.put("username", blankToNull(req.username()));
        }
        if (!blank(req.password())) putSecret(d, "password", req.password());
        if (req.authSource() != null) d.put("authSource", blankToNull(req.authSource()));
        if (req.caFile() != null) d.put("caFile", blankToNull(req.caFile()));
        if (req.clientCertificateKeyFile() != null) d.put("clientCertificateKeyFile", blankToNull(req.clientCertificateKeyFile()));
        if (req.urls() != null) {
            List<Document> urls = new ArrayList<>();
            for (UrlEntry u : req.urls()) {
                if (u == null || blank(u.url())) continue;
                String url = u.url().trim();
                if (!url.matches("(?i)https?://\\S+")) throw new IllegalArgumentException("Not a web address: " + url);
                urls.add(new Document("label", blank(u.label()) ? url : u.label().trim()).append("url", url));
            }
            d.put("urls", urls);
        }
        if (req.liveSync() != null) d.put("liveSync", req.liveSync());
        if (req.liveSyncMinutes() != null) d.put("liveSyncMinutes", Math.max(1, Math.min(1440, req.liveSyncMinutes())));
        if (req.apiUamUrl() != null) d.put("apiUamUrl", webAddress(req.apiUamUrl()));
        if (req.apiCandsUrl() != null) d.put("apiCandsUrl", webAddress(req.apiCandsUrl()));
        if (req.apiAcqUrl() != null) d.put("apiAcqUrl", webAddress(req.apiAcqUrl()));
        if (req.apiSwitchUrl() != null) d.put("apiSwitchUrl", webAddress(req.apiSwitchUrl()));
        if (req.apiUsername() != null) {
            if (!Objects.equals(blankToNull(req.apiUsername()), d.getString("apiUsername"))) d.remove("apiPasswordEnc");
            d.put("apiUsername", blankToNull(req.apiUsername()));
        }
        if (!blank(req.apiPassword())) {
            if (cipher == null) throw new IllegalStateException("Set PLATFORM_SECRET_KEY on the server to save credentials");
            d.put("apiPasswordEnc", cipher.encrypt(req.apiPassword()));
        }
        if (req.schemeGroups() != null) {
            List<Document> gs = new ArrayList<>();
            Set<String> seen = new java.util.HashSet<>();
            for (SchemeGroup g : req.schemeGroups()) {
                if (g == null || blank(g.group())) continue;
                String values = g.values() == null ? "" : g.values().trim();
                for (String v : values.split(",")) {
                    if (!v.isBlank() && !seen.add(v.trim())) throw new IllegalArgumentException("Scheme code " + v.trim() + " is in two groups");
                }
                gs.add(new Document("group", g.group().trim()).append("values", values));
            }
            d.put("schemeGroups", gs);
        }
        d.put("updatedBy", user);
        d.put("updatedAt", new Date());
        boolean reconnect = Objects.equals(code, active.code());
        if (reconnect) refuseWhileRunning();
        app.getCollection(ENVIRONMENTS).replaceOne(new Document("_id", code), d, new ReplaceOptions().upsert(true));
        audit.record(user, isNew ? "ENVIRONMENT_CREATED" : "ENVIRONMENT_UPDATED", code,
                Map.of("uri", String.valueOf(ReadOnlyMongoGateway.redact(uriOf(d)))));
        if (reconnect) connect(d);
        return detail(code);
    }

    public void delete(String rawCode, String user) {
        String code = normalise(rawCode);
        if (Objects.equals(code, active.code())) throw new IllegalStateException("Switch to another environment before deleting " + code);
        app.getCollection(ENVIRONMENTS).deleteOne(new Document("_id", code));
        audit.record(user, "ENVIRONMENT_DELETED", code, Map.of());
    }

    /** Makes the environment active. Does not need the database to be reachable (the status shows that). */
    public Map<String, Object> activate(String rawCode, String user) {
        String code = normalise(rawCode);
        Document d = find(code);
        if (d == null) throw new IllegalArgumentException("Unknown environment " + code);
        refuseWhileRunning();
        connect(d);
        app.getCollection(SETTINGS).replaceOne(new Document("_id", "activeEnvironment"),
                new Document("_id", "activeEnvironment").append("code", code).append("by", user).append("at", new Date()),
                new ReplaceOptions().upsert(true));
        audit.record(user, "ENVIRONMENT_ACTIVATED", code, Map.of());
        return list();
    }

    /** Connects with the saved settings (overridden by any non-blank request values), pings and checks roles. */
    public Map<String, Object> test(String rawCode, EnvRequest req) {
        String code = normalise(rawCode);
        Document d = find(code);
        Document merged = d == null ? new Document("_id", code) : new Document(d);
        rejectMaskedPassword(req);
        if (req != null) {
            if (!blank(req.uri())) merged.put("uriPlain", req.uri().trim());
            if (!blank(req.database())) merged.put("database", req.database().trim());
            if (!blank(req.username())) merged.put("username", req.username().trim());
            if (!blank(req.password())) merged.put("passwordPlain", req.password());
            if (!blank(req.authSource())) merged.put("authSource", req.authSource().trim());
            if (req.caFile() != null) merged.put("caFile", blankToNull(req.caFile()));
            if (req.clientCertificateKeyFile() != null) merged.put("clientCertificateKeyFile", blankToNull(req.clientCertificateKeyFile()));
        }
        PlatformProperties.Source s;
        try {
            s = toSource(merged);
        } catch (RuntimeException e) {
            return Map.of("ok", false, "problem", e.getMessage());
        }
        Connected c = ReadOnlyMongoGateway.connect(s, null);
        if (c.client() == null) return Map.of("ok", false, "problem", String.valueOf(c.problem()));
        try {
            return probe(c.client(), s);
        } finally {
            if (c.owns()) c.client().close();
        }
    }

    /** Startup: re-activate the saved environment unless the source comes from environment variables. */
    void restore() {
        PlatformProperties.Source env = properties.getSource();
        if (env.isUseApplicationClient() || (env.getUri() != null && !env.getUri().isBlank())) return;
        Document a = app.getCollection(SETTINGS).find(new Document("_id", "activeEnvironment")).first();
        if (a == null) return;
        Document d = find(a.getString("code"));
        if (d == null) return;
        try {
            connect(d);
        } catch (RuntimeException e) {
            active.set(d.getString("_id"), d.getString("name"));
            log.warn("Environment {} restored but not connected: {}", d.getString("_id"), e.getMessage());
        }
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private void connect(Document d) {
        PlatformProperties.Source s = toSource(d);
        Connected c = ReadOnlyMongoGateway.connect(s, null);
        gateway.reconnect(s, c);
        active.set(d.getString("_id"), d.getString("name"));
    }

    private PlatformProperties.Source toSource(Document d) {
        PlatformProperties.Source env = properties.getSource();
        PlatformProperties.Source s = new PlatformProperties.Source();
        String uri = d.containsKey("uriPlain") ? d.getString("uriPlain") : uriOf(d);
        s.setUri(uri);
        String db = d.getString("database");
        if (blank(db) && uri != null) {
            try {
                db = new ConnectionString(com.fintech.qa.csa.source.TlsSupport.extract(uri).uri()).getDatabase();
            } catch (RuntimeException ignored) {
                // reported when connecting
            }
        }
        s.setDatabase(db);
        s.setUsername(d.getString("username"));
        s.setPassword(d.containsKey("passwordPlain") ? d.getString("passwordPlain")
                : d.containsKey("passwordEnc") ? decrypt(d.getString("passwordEnc")) : null);
        s.setAuthSource(blank(d.getString("authSource")) ? "admin" : d.getString("authSource"));
        s.setCaFile(d.getString("caFile"));
        s.setClientCertificateKeyFile(d.getString("clientCertificateKeyFile"));
        s.setBatchSize(env.getBatchSize());
        s.setQueryTimeoutMs(env.getQueryTimeoutMs());
        s.setMaxPoolSize(env.getMaxPoolSize());
        return s;
    }

    private Map<String, Object> probe(MongoClient client, PlatformProperties.Source s) {
        Map<String, Object> out = new LinkedHashMap<>();
        List<String> warnings = new ArrayList<>();
        if (s.getUri() != null && s.getUri().toLowerCase().contains("tlsallowinvalidcertificates=true")) {
            warnings.add("tlsAllowInvalidCertificates=true – the server certificate is not verified (the CA file is not used)");
        }
        try {
            long start = System.nanoTime();
            var db = client.getDatabase(s.getDatabase());
            db.runCommand(new Document("ping", 1));
            out.put("latencyMs", (System.nanoTime() - start) / 1_000_000);
            List<String> names = db.listCollectionNames().into(new ArrayList<>());
            names.sort(String::compareTo);
            out.put("database", s.getDatabase());
            out.put("collectionCount", names.size());
            out.put("collections", names.size() > 300 ? names.subList(0, 300) : names);
            if (names.isEmpty()) warnings.add("Database '" + s.getDatabase() + "' has no collections visible to this user");
            List<String> roles = new ArrayList<>();
            try {
                Document status = db.runCommand(new Document("connectionStatus", 1));
                if (status.get("authInfo") instanceof Document ai && ai.get("authenticatedUserRoles") instanceof List<?> rs) {
                    for (Object r : rs) if (r instanceof Document x) roles.add(x.getString("role") + "@" + x.getString("db"));
                }
            } catch (RuntimeException e) {
                warnings.add("Could not read the user's roles: " + e.getMessage());
            }
            out.put("roles", roles);
            boolean writable = roles.stream().anyMatch(r -> WRITE_ROLES.contains(r.substring(0, r.indexOf('@'))));
            if (writable) warnings.add("This user can WRITE. The platform only reads, but a read-only user is required – please use one");
            else if (roles.isEmpty()) warnings.add("No roles reported – cannot confirm the user is read-only");
            out.put("readOnlyUser", !writable && !roles.isEmpty());
            out.put("ok", true);
        } catch (RuntimeException e) {
            out.put("ok", false);
            out.put("problem", ReadOnlyMongoGateway.explain(e));
        }
        out.put("warnings", warnings);
        return out;
    }

    private List<Document> all() {
        return app.getCollection(ENVIRONMENTS).find().sort(new Document("order", 1).append("_id", 1)).into(new ArrayList<>());
    }

    private Document find(String code) {
        return code == null ? null : app.getCollection(ENVIRONMENTS).find(new Document("_id", code)).first();
    }

    private String uriOf(Document d) {
        if (d.containsKey("uriEnc")) return decrypt(d.getString("uriEnc"));
        return d.getString("uri");
    }

    /** Connection strings with credentials and passwords are stored only encrypted. */
    private void putSecret(Document d, String field, String value) {
        boolean secret = field.equals("password") || value.contains("@");
        if (secret) {
            if (cipher == null) throw new IllegalStateException("Set PLATFORM_SECRET_KEY on the server to save credentials");
            d.remove(field);
            d.put(field + "Enc", cipher.encrypt(value));
        } else {
            d.remove(field + "Enc");
            d.put(field, value);
        }
    }

    private String decrypt(String v) {
        if (cipher == null) throw new IllegalStateException("Saved credentials are encrypted but PLATFORM_SECRET_KEY is not set");
        return cipher.decrypt(v);
    }

    private void refuseWhileRunning() {
        if (executions.isRunning()) {
            throw new IllegalStateException("A validation is running – wait for it to finish before changing the environment");
        }
    }

    /** Compass and this page show passwords as ***** – a copied, masked connection string can never log in. */
    private static void rejectMaskedPassword(EnvRequest req) {
        if (req == null || blank(req.uri())) return;
        if (req.uri().matches("(?s)mongodb(\\+srv)?://[^/@]*:\\*+@.*")) {
            throw new IllegalArgumentException("The connection string has a masked password (*****), as copied from MongoDB Compass. "
                    + "Paste it with the real password, or leave the field empty to keep the saved connection.");
        }
    }

    private static String normalise(String code) {
        String c = code == null ? "" : code.trim().toUpperCase();
        if (!CODE.matcher(c).matches()) throw new IllegalArgumentException("Environment code must be 1–20 of A–Z, 0–9, _ or -");
        return c;
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static String blankToNull(String s) {
        return blank(s) ? null : s.trim();
    }
}
