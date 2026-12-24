package com.fintech.qa.csa.execution;

import com.fintech.qa.csa.audit.AuditService;
import com.fintech.qa.csa.config.PlatformConfig;
import com.fintech.qa.csa.config.PlatformConfigLoader;
import com.fintech.qa.csa.exception.ExceptionRecord;
import com.fintech.qa.csa.source.ReadOnlyMongoGateway;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import jakarta.annotation.PreDestroy;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Orchestrates executions. Executions run one at a time on a dedicated thread; results, exceptions and detailed
 * per-record results go to the application database only.
 */
@Service
public class ExecutionService {

    private static final Logger log = LoggerFactory.getLogger(ExecutionService.class);
    private static final int FLUSH = 500;

    private final MongoTemplate app;
    private final PlatformConfigLoader configLoader;
    private final ReadOnlyMongoGateway gateway;
    private final Map<ModuleName, ValidationModule> modules = new EnumMap<>(ModuleName.class);
    private final AuditService audit;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "validation-execution");
        t.setDaemon(true);
        return t;
    });

    public ExecutionService(MongoTemplate app, PlatformConfigLoader configLoader, ReadOnlyMongoGateway gateway,
                            List<ValidationModule> beans, AuditService audit) {
        this.app = app;
        this.configLoader = configLoader;
        this.gateway = gateway;
        this.audit = audit;
        for (ValidationModule b : beans) {
            b.names().forEach(n -> modules.put(n, b));
        }
    }

    private com.fintech.qa.csa.configuration.ActiveEnvironment activeEnvironment;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setActiveEnvironment(com.fintech.qa.csa.configuration.ActiveEnvironment a) {
        this.activeEnvironment = a;
    }

    private String envCode() {
        return activeEnvironment == null ? null : activeEnvironment.code();
    }

    /** Executions of the active environment only (null environment = environment-variable / test setup). */
    private Criteria envCriteria() {
        return Criteria.where("environment").is(envCode());
    }

    public boolean isRunning() {
        return app.exists(new Query(Criteria.where("status").is(ExecutionStatus.RUNNING)), Execution.class);
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }

    /** Starts an execution asynchronously and returns it in RUNNING state. */
    public Execution start(LocalDate businessDate, List<ModuleName> requested, String trigger, String user) {
        Execution e = create(businessDate, trigger, user);
        executor.submit(() -> execute(e, requested));
        return e;
    }

    /** Runs an execution synchronously (scheduler, tests). */
    public Execution runSync(LocalDate businessDate, List<ModuleName> requested, String trigger, String user) {
        Execution e = create(businessDate, trigger, user);
        execute(e, requested);
        return e;
    }

    private Execution create(LocalDate businessDate, String trigger, String user) {
        Execution e = new Execution();
        e.id = "EXE-" + DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").format(Instant.now().atZone(java.time.ZoneId.of("Asia/Kolkata")))
                + "-" + UUID.randomUUID().toString().substring(0, 6);
        e.businessDate = businessDate;
        e.trigger = trigger;
        e.environment = envCode();
        e.triggeredBy = user;
        e.startedAt = Instant.now();
        ReadOnlyMongoGateway.SourceStatus st = gateway.status();
        e.dataSource = st.configured() ? "mongodb:" + st.database() : "NOT CONFIGURED";
        e.configLabel = configLoader.get().label;
        app.save(e);
        audit.record(user, "EXECUTION_STARTED", e.id, Map.of("businessDate", businessDate.toString(), "trigger", trigger));
        return e;
    }

    private void execute(Execution e, List<ModuleName> requested) {
        PlatformConfig config = configLoader.get();
        List<ExceptionRecord> buffer = new ArrayList<>();
        Map<String, List<Document>> results = new HashMap<>();
        ExecutionContext ctx = new ExecutionContext(e.id, e.businessDate, config, gateway,
                rec -> {
                    buffer.add(rec);
                    if (buffer.size() >= FLUSH) flushExceptions(buffer);
                },
                (kind, doc) -> {
                    List<Document> list = results.computeIfAbsent(kind, k -> new ArrayList<>());
                    list.add(doc);
                    if (list.size() >= FLUSH) flushResults(kind, list);
                });
        List<ModuleName> toRun = requested == null || requested.isEmpty() ? List.of(ModuleName.values()) : requested;
        ExecutionStatus overall = null;
        for (ModuleName name : toRun) {
            ValidationModule module = modules.get(name);
            ModuleRun run;
            if (module == null) {
                run = new ModuleRun(name);
                run.block("Module not implemented");
                run.finish();
            } else {
                try {
                    run = module.run(name, ctx);
                } catch (RuntimeException ex) {
                    log.error("Module {} failed in {}", name, e.id, ex);
                    run = new ModuleRun(name).failWith(ex);
                }
            }
            e.modules.add(run);
            overall = ExecutionStatus.worst(overall, run.status);
            app.save(e);
        }
        flushExceptions(buffer);
        results.forEach(this::flushResults);
        e.status = overall == null ? ExecutionStatus.INCOMPLETE : overall;
        e.endedAt = Instant.now();
        app.save(e);
        audit.record(e.triggeredBy, "EXECUTION_FINISHED", e.id, Map.of("status", e.status.name()));
    }

    private void flushExceptions(List<ExceptionRecord> buffer) {
        if (!buffer.isEmpty()) {
            app.insert(new ArrayList<>(buffer), ExceptionRecord.class);
            buffer.clear();
        }
    }

    private void flushResults(String kind, List<Document> list) {
        if (!list.isEmpty()) {
            app.getCollection(kind).insertMany(new ArrayList<>(list));
            list.clear();
        }
    }

    public List<Execution> history(int limit) {
        return app.find(new Query(envCriteria()).with(Sort.by(Sort.Direction.DESC, "startedAt")).limit(limit), Execution.class);
    }

    public Execution get(String id) {
        return app.findById(id, Execution.class);
    }

    /** Latest finished execution that contains the given module. */
    public Execution latestWith(ModuleName module) {
        return app.findOne(new Query(new Criteria().andOperator(envCriteria(), Criteria.where("modules.module").is(module).and("status").ne(ExecutionStatus.RUNNING)))
                .with(Sort.by(Sort.Direction.DESC, "startedAt")), Execution.class);
    }

    public Execution latest() {
        return app.findOne(new Query(new Criteria().andOperator(envCriteria(), Criteria.where("status").ne(ExecutionStatus.RUNNING)))
                .with(Sort.by(Sort.Direction.DESC, "startedAt")), Execution.class);
    }

    public List<Document> detailedResults(String kind, String executionId, String filterField, Object filterValue, int limit) {
        Document q = new Document("executionId", executionId);
        if (filterField != null && filterValue != null) q.append(filterField, filterValue);
        return app.getCollection(kind).find(q).projection(new Document("_id", 0)).limit(limit).into(new ArrayList<>());
    }
}
