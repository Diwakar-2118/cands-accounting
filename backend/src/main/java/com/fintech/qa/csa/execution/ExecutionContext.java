package com.fintech.qa.csa.execution;

import com.fintech.qa.csa.config.PlatformConfig;
import com.fintech.qa.csa.config.PlatformConfig.CategoryMapping;
import com.fintech.qa.csa.core.FieldPaths;
import com.fintech.qa.csa.core.Masking;
import com.fintech.qa.csa.core.RuleResult;
import com.fintech.qa.csa.core.Severity;
import com.fintech.qa.csa.exception.ExceptionRecord;
import com.fintech.qa.csa.source.ReadOnlyMongoGateway;
import org.bson.Document;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** Everything a module needs for one run: configuration snapshot, source gateway, exception sink. */
public class ExecutionContext {

    private final String executionId;
    private final LocalDate businessDate;
    private final PlatformConfig config;
    private final ReadOnlyMongoGateway gateway;
    private final Consumer<ExceptionRecord> sink;
    private final java.util.function.BiConsumer<String, Document> resultSink;

    public ExecutionContext(String executionId, LocalDate businessDate, PlatformConfig config,
                            ReadOnlyMongoGateway gateway, Consumer<ExceptionRecord> sink) {
        this(executionId, businessDate, config, gateway, sink, (k, d) -> { });
    }

    public ExecutionContext(String executionId, LocalDate businessDate, PlatformConfig config,
                            ReadOnlyMongoGateway gateway, Consumer<ExceptionRecord> sink,
                            java.util.function.BiConsumer<String, Document> resultSink) {
        this.executionId = executionId;
        this.businessDate = businessDate;
        this.config = config;
        this.gateway = gateway;
        this.sink = sink;
        this.resultSink = resultSink;
    }

    /** Stores a detailed per-record result (e.g. a matching result) in the application database. */
    public void storeResult(String kind, Document result) {
        result.put("executionId", executionId);
        result.put("businessDate", businessDate.toString());
        resultSink.accept(kind, result);
    }

    public String executionId() { return executionId; }
    public LocalDate businessDate() { return businessDate; }
    public PlatformConfig config() { return config; }
    public ReadOnlyMongoGateway gateway() { return gateway; }

    public ZoneId zone() {
        return ZoneId.of(config.businessTimezone == null ? "UTC" : config.businessTimezone);
    }

    /** Returns the mapping or null; records a blocking issue on the run when missing. */
    public CategoryMapping requireCategory(String logical, ModuleRun run) {
        CategoryMapping m = logical == null ? null : config.categories.get(logical);
        if (m == null || !m.isConfigured()) {
            run.block("Logical category " + logical + " is not mapped to a collection (DEP-02)");
            return null;
        }
        if (!run.sourceCollections.contains(m.collection)) {
            run.sourceCollections.add(m.collection);
        }
        return m;
    }

    public boolean requireSource(ModuleRun run) {
        if (gateway == null || !gateway.isConfigured()) {
            run.block("Source MongoDB is not configured (DEP-01): "
                    + (gateway == null ? "no gateway" : gateway.getConfigurationProblem()));
            return false;
        }
        return true;
    }

    /**
     * Builds the MQL filter for a category on a range of business dates (inclusive), honouring the mapping's
     * baseFilter and date representation. Returns null when no date field is mapped and scans are not allowed.
     */
    public Document businessDateFilter(CategoryMapping m, LocalDate from, LocalDate to) {
        Document filter = new Document();
        if (m.baseFilter != null) {
            filter.putAll(m.baseFilter);
        }
        if (m.businessDateField == null || m.businessDateField.isBlank()) {
            return m.allowCollectionScan ? filter : null;
        }
        if (m.businessDateFormat != null && !m.businessDateFormat.isBlank()) {
            DateTimeFormatter f = DateTimeFormatter.ofPattern(m.businessDateFormat);
            if (from.equals(to)) {
                filter.put(m.businessDateField, from.format(f));
            } else {
                List<String> values = from.datesUntil(to.plusDays(1)).map(d -> d.format(f)).toList();
                filter.put(m.businessDateField, new Document("$in", values));
            }
        } else {
            Instant start = from.atStartOfDay(zone()).toInstant();
            Instant end = to.plusDays(1).atStartOfDay(zone()).toInstant();
            filter.put(m.businessDateField, new Document("$gte", Date.from(start)).append("$lt", Date.from(end)));
        }
        return filter;
    }

    public Document businessDateFilter(CategoryMapping m) {
        return businessDateFilter(m, businessDate, businessDate);
    }

    /** Creates and emits an exception record for a failed rule. */
    public ExceptionRecord raise(ModuleName module, RuleResult r, RecordRef ref, Map<String, Object> evidence,
                                 String ruleSource) {
        ExceptionRecord e = new ExceptionRecord();
        e.executionId = executionId;
        e.businessDate = businessDate;
        e.module = module;
        e.ruleId = r.ruleId();
        e.severity = r.severity() == null ? Severity.MEDIUM : r.severity();
        e.field = r.field();
        e.expectedValue = Masking.maskPan(r.expected());
        e.actualValue = Masking.maskPan(r.actual());
        e.failureReason = Masking.maskPan(r.message());
        if (ref != null) {
            e.transactionId = ref.transactionId();
            e.rrn = ref.rrn();
            e.arn = ref.arn();
            e.processor = ref.processor();
            e.paymentMethod = ref.paymentMethod();
            e.category = ref.category();
            e.collection = ref.collection();
            e.documentId = ref.documentId();
        }
        if (evidence != null) {
            e.evidence = Masking.sanitize(new Document(evidence));
        }
        e.ruleSource = ruleSource;
        e.detectedAt = Instant.now();
        sink.accept(e);
        return e;
    }

    /** Lightweight reference to a source record used in exceptions. */
    public record RecordRef(String collection, String documentId, String transactionId, String rrn, String arn,
                            String processor, String paymentMethod, String category) {

        public static RecordRef of(CategoryMapping m, Document d) {
            return new RecordRef(m.collection, FieldPaths.asString(d.get(m.idField == null ? "_id" : m.idField)),
                    str(m, d, "transactionId"), str(m, d, "rrn"), str(m, d, "arn"), str(m, d, "processorName"),
                    str(m, d, "paymentMethod"), str(m, d, "category"));
        }

        private static String str(CategoryMapping m, Document d, String logical) {
            String path = m.path(logical);
            return path == null ? null : FieldPaths.asString(FieldPaths.get(d, path));
        }
    }

    public static Map<String, Object> evidence(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            m.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return m;
    }
}
