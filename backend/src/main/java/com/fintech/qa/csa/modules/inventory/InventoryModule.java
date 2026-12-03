package com.fintech.qa.csa.modules.inventory;

import com.fintech.qa.csa.config.PlatformConfig.CategoryMapping;
import com.fintech.qa.csa.config.PlatformConfig.ExpectedItem;
import com.fintech.qa.csa.config.PlatformConfig.FileNameTimestamp;
import com.fintech.qa.csa.config.PlatformConfig.InventoryConfig;
import com.fintech.qa.csa.core.FieldPaths;
import com.fintech.qa.csa.core.RecordView;
import com.fintech.qa.csa.core.RuleResult;
import com.fintech.qa.csa.core.Severity;
import com.fintech.qa.csa.execution.ExecutionContext;
import com.fintech.qa.csa.execution.ExecutionContext.RecordRef;
import com.fintech.qa.csa.execution.ModuleName;
import com.fintech.qa.csa.execution.ModuleRun;
import com.fintech.qa.csa.execution.ValidationModule;
import org.bson.Document;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Date;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.Collections;

/**
 * Modules 4 and 5 – expected vs actual inventory of C&S reports, incoming files and outgoing files.
 * Each expected item gets the lifecycle Expected → Generated → Downloaded → Validated → Processed → Failed.
 */
@Component
public class InventoryModule implements ValidationModule {

    private static final Pattern DATE_TOKEN = Pattern.compile("\\{([yMd]+)}");

    @Override
    public List<ModuleName> names() {
        return List.of(ModuleName.REPORTS, ModuleName.INCOMING_FILES, ModuleName.OUTGOING_FILES);
    }

    @Override
    public ModuleRun run(ModuleName name, ExecutionContext ctx) {
        InventoryConfig cfg = switch (name) {
            case REPORTS -> ctx.config().reportInventory;
            case INCOMING_FILES -> ctx.config().incomingFileInventory;
            default -> ctx.config().outgoingFileInventory;
        };
        return run(name, ctx, cfg);
    }

    public ModuleRun run(ModuleName name, ExecutionContext ctx, InventoryConfig cfg) {
        ModuleRun run = new ModuleRun(name);
        if (cfg == null || cfg.category == null) {
            run.block("Inventory category not configured – completeness cannot be confirmed (" + dep(name) + ")");
            return run.finish();
        }
        if (!ctx.requireSource(run)) return run.finish();
        CategoryMapping m = ctx.requireCategory(cfg.category, run);
        if (m == null) return run.finish();
        if (cfg.expected.isEmpty()) {
            run.block("Expected inventory is not configured – completeness cannot be confirmed (" + dep(name) + ")");
        }
        LocalDate bd = ctx.businessDate();
        int minOff = cfg.expected.stream().mapToInt(e -> e.generatedOnDayOffset).min().orElse(0);
        int maxOff = cfg.expected.stream().mapToInt(e -> e.generatedOnDayOffset).max().orElse(0);
        Document filter = ctx.businessDateFilter(m, bd.plusDays(minOff), bd.plusDays(maxOff));
        if (filter == null) {
            run.block("Category " + cfg.category + " has no businessDateField and scans are not allowed");
            return run.finish();
        }

        List<RecordView> actuals = new ArrayList<>();
        run.expectedCount = ctx.gateway().count(m.collection, filter);
        run.fetched = ctx.gateway().streamById(m.collection, filter, m.idField, d -> actuals.add(new RecordView(d, m)));
        run.processed = run.fetched;

        Set<RecordView> claimed = Collections.newSetFromMap(new IdentityHashMap<>());
        List<Map<String, Object>> rows = new ArrayList<>();
        Map<String, Long> totals = new LinkedHashMap<>();
        for (String k : List.of("expected", "notScheduledToday", "generated", "downloaded", "validated", "processed",
                "failed", "missing", "duplicate", "delayed", "unexpected")) totals.put(k, 0L);

        for (ExpectedItem item : cfg.expected) {
            if (!scheduled(item, bd)) {
                totals.merge("notScheduledToday", 1L, Long::sum);
                continue;
            }
            totals.merge("expected", 1L, Long::sum);
            List<RecordView> hits = new ArrayList<>(actuals.stream().filter(a -> matches(item, a, bd)).toList());
            claimed.addAll(hits);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("expectedId", item.id);
            row.put("name", item.name);
            row.put("reportType", item.reportType);
            row.put("processor", item.processor);
            row.put("expected", true);
            row.put("schedule", Map.of("days", item.days, "cutoffTime", String.valueOf(item.cutoffTime),
                    "generatedOnDayOffset", item.generatedOnDayOffset, "expectedOn", bd.plusDays(item.generatedOnDayOffset).toString()));
            List<String> issues = new ArrayList<>();
            List<RuleResult> results = new ArrayList<>();
            if (hits.isEmpty()) {
                results.add(RuleResult.fail("INV-MISSING", Severity.CRITICAL, "fileName", describe(item, bd), "not found",
                        "Expected " + label(name) + " '" + item.name + "' was not generated"));
                row.put("generated", false);
                totals.merge("missing", 1L, Long::sum);
            } else {
                row.put("generated", true);
                totals.merge("generated", 1L, Long::sum);
                if (hits.size() > 1 && item.allowRegeneration) {
                    // several runs a day are legitimate: validate the latest run, report the count
                    results.add(RuleResult.pass("INV-DUPLICATE"));
                    row.put("regenerations", hits.size() - 1);
                    hits = latestFirst(hits, cfg, ctx.zone());
                } else if (hits.size() > 1) {
                    totals.merge("duplicate", 1L, Long::sum);
                    results.add(RuleResult.fail("INV-DUPLICATE", Severity.HIGH, "fileName", "1 file",
                            hits.size() + " files: " + hits.stream().map(h -> h.str("fileName")).toList(),
                            "Duplicate " + label(name) + " for '" + item.name + "'"));
                } else {
                    results.add(RuleResult.pass("INV-DUPLICATE"));
                }
                RecordView a = hits.get(0);
                row.put("actualFileName", a.str("fileName"));
                row.put("documentId", a.documentId());
                row.put("generationTime", String.valueOf(FieldPaths.asString(a.raw("generationTime"))));
                row.put("fileStatus", a.str("fileStatus"));
                row.put("fileFlag", a.str("fileFlag"));
                row.put("recordCount", a.str("recordCount"));
                row.put("fileSize", a.str("fileSize"));
                row.put("rejectedCount", a.str("rejectedCount"));
                row.put("errorMessage", a.str("errorMessage"));
                results.addAll(checkActual(item, a, cfg, bd, ctx.zone(), name));
                Boolean downloaded = cfg.downloadedStatuses.isEmpty() ? null : cfg.downloadedStatuses.contains(a.str("downloadStatus"));
                row.put("downloaded", downloaded);
                if (Boolean.TRUE.equals(downloaded)) totals.merge("downloaded", 1L, Long::sum);
                boolean processed = cfg.processedStatuses.contains(a.str("fileStatus"));
                row.put("processed", processed);
                if (processed) totals.merge("processed", 1L, Long::sum);
                if (results.stream().anyMatch(r -> r.ruleId().equals("INV-DELAYED") && r.outcome().isDefect())) {
                    totals.merge("delayed", 1L, Long::sum);
                }
            }
            boolean defect = results.stream().anyMatch(r -> r.outcome().isDefect());
            row.put("validated", !hits.isEmpty() && !defect);
            row.put("failed", defect);
            if (defect) totals.merge("failed", 1L, Long::sum); else totals.merge("validated", 1L, Long::sum);
            results.forEach(run::record);
            if (defect) run.recordsFailed++; else run.recordsPassed++;
            RecordView ref = hits.isEmpty() ? null : hits.get(0);
            for (RuleResult r : results) {
                if (r.outcome().isDefect()) {
                    issues.add(r.ruleId() + ": " + r.message());
                    ctx.raise(name, r, ref == null ? new RecordRef(m.collection, null, null, null, null, item.processor, null, null)
                                    : new RecordRef(m.collection, ref.documentId(), null, null, null, item.processor, null, null),
                            ExecutionContext.evidence("expectedItem", item.id, "expectedName", item.name,
                                    "fileName", ref == null ? null : ref.str("fileName")), "expected inventory item " + item.id);
                    run.exceptionsRaised++;
                }
            }
            row.put("issues", issues);
            rows.add(row);
        }

        if (!cfg.expected.isEmpty()) {
            for (RecordView a : actuals) {
                if (claimed.contains(a)) continue;
                totals.merge("unexpected", 1L, Long::sum);
                RuleResult r = RuleResult.fail("INV-UNEXPECTED", Severity.LOW, "fileName", "matches an expected item",
                        a.str("fileName"), "Unexpected " + label(name) + " not in expected inventory");
                run.record(r);
                run.recordsFailed++;
                ctx.raise(name, r, new RecordRef(m.collection, a.documentId(), null, null, null, a.str("processorName"), null, null),
                        ExecutionContext.evidence("fileName", a.str("fileName"), "reportType", a.str("reportType")), null);
                run.exceptionsRaised++;
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("expected", false);
                row.put("generated", true);
                row.put("actualFileName", a.str("fileName"));
                row.put("reportType", a.str("reportType"));
                row.put("fileStatus", a.str("fileStatus"));
                row.put("errorMessage", a.str("errorMessage"));
                row.put("issues", List.of("INV-UNEXPECTED: not in expected inventory"));
                rows.add(row);
            }
        } else {
            run.metrics.put("unverifiedActuals", actuals.stream().map(a -> a.str("fileName")).toList());
        }
        sequenceCheck(actuals, name, ctx, run, m, cfg);
        fileLevelChecks(actuals, name, ctx, run, m, cfg);

        run.metrics.put("totals", totals);
        run.metrics.put("rows", rows);
        return run.finish();
    }

    List<RuleResult> checkActual(ExpectedItem item, RecordView a, InventoryConfig cfg, LocalDate bd, ZoneId zone, ModuleName name) {
        List<RuleResult> out = new ArrayList<>();
        // Delay
        if (item.cutoffTime == null) {
            out.add(RuleResult.notConfigured("INV-DELAYED", "cutoffTime for " + item.id));
        } else {
            LocalDateTime generated = generatedAt(a, zone, cfg.generationTimeFormat);
            if (generated == null) {
                out.add(RuleResult.fail("INV-DELAYED", Severity.MEDIUM, "generationTime", "timestamp", "missing",
                        "Generation time missing; delay cannot be checked"));
            } else {
                LocalDateTime cutoff = bd.plusDays(item.generatedOnDayOffset).atTime(LocalTime.parse(item.cutoffTime));
                out.add(generated.isAfter(cutoff)
                        ? RuleResult.fail("INV-DELAYED", Severity.MEDIUM, "generationTime", "<= " + cutoff, generated.toString(),
                        label(name) + " generated after cut-off")
                        : RuleResult.pass("INV-DELAYED"));
            }
        }
        // Status
        String status = a.str("fileStatus");
        if (cfg.processedStatuses.isEmpty()) {
            out.add(RuleResult.notConfigured("INV-STATUS", "processedStatuses"));
        } else if (status != null && cfg.failedStatuses.contains(status)) {
            String err = a.str("errorMessage");
            out.add(RuleResult.fail("INV-STATUS", Severity.HIGH, "fileStatus", "one of " + cfg.processedStatuses, status,
                    label(name) + " processing failed" + (err == null ? "" : ": " + err)));
        } else if (status == null || !cfg.processedStatuses.contains(status)) {
            out.add(RuleResult.fail("INV-STATUS", Severity.MEDIUM, "fileStatus", "one of " + cfg.processedStatuses,
                    String.valueOf(status), label(name) + " generated but not processed"));
        } else {
            out.add(RuleResult.pass("INV-STATUS"));
        }
        // Flag
        if (cfg.validFlags.isEmpty()) {
            out.add(RuleResult.notConfigured("INV-FLAG", "validFlags"));
        } else {
            String flag = a.str("fileFlag");
            out.add(flag != null && cfg.validFlags.contains(flag) ? RuleResult.pass("INV-FLAG")
                    : RuleResult.fail("INV-FLAG", Severity.MEDIUM, "fileFlag", "one of " + cfg.validFlags, String.valueOf(flag), "Invalid file flag"));
        }
        // Empty / counts
        Long size = num(a.raw("fileSize"));
        Long records = num(a.raw("recordCount"));
        if (!item.allowEmpty && ((size != null && size == 0) || (records != null && records == 0))) {
            out.add(RuleResult.fail("INV-EMPTY", Severity.HIGH, size != null && size == 0 ? "fileSize" : "recordCount", "> 0", "0",
                    label(name) + " is empty"));
        } else if (size == null && records == null) {
            out.add(RuleResult.notApplicable("INV-EMPTY", "no size / record count available"));
        } else {
            out.add(RuleResult.pass("INV-EMPTY"));
        }
        Long trailer = num(a.raw("trailerRecordCount"));
        if (records != null && trailer != null) {
            out.add(records.equals(trailer) ? RuleResult.pass("INV-COUNT")
                    : RuleResult.fail("INV-COUNT", Severity.HIGH, "recordCount", "trailer count " + trailer, String.valueOf(records),
                    "Record count differs from trailer count"));
        }
        Long rejected = num(a.raw("rejectedCount"));
        if (rejected != null) {
            out.add(rejected == 0 ? RuleResult.pass("INV-REJECTED")
                    : RuleResult.fail("INV-REJECTED", Severity.MEDIUM, "rejectedCount", "0", String.valueOf(rejected),
                    rejected + " record(s) rejected"));
        }
        return out;
    }

    private void sequenceCheck(List<RecordView> actuals, ModuleName name, ExecutionContext ctx, ModuleRun run, CategoryMapping m,
                               InventoryConfig cfg) {
        if (actuals.isEmpty()) return;
        Pattern seqRx = cfg.fileNameSequenceRegex == null ? null : Pattern.compile(cfg.fileNameSequenceRegex);
        if (seqRx == null && !actuals.get(0).mapped("fileSequence")) return;
        Map<String, List<Long>> byType = new TreeMap<>();
        for (RecordView a : actuals) {
            Long seq;
            String key;
            if (seqRx != null) {
                String fn = a.str("fileName");
                Matcher mt = fn == null ? null : seqRx.matcher(fn);
                seq = mt != null && mt.find() ? num(mt.group(1)) : null;
                key = a.str("reportType") + " / " + a.str("fileFlag") + " / " + extension(fn);
            } else {
                seq = num(a.raw("fileSequence"));
                key = String.valueOf(a.str("reportType"));
            }
            if (seq != null) byType.computeIfAbsent(key, k -> new ArrayList<>()).add(seq);
        }
        byType.forEach((type, seqs) -> {
            Collections.sort(seqs);
            for (int i = 1; i < seqs.size(); i++) {
                long prev = seqs.get(i - 1), cur = seqs.get(i);
                if (cur == prev) {
                    RuleResult r = RuleResult.fail("INV-SEQUENCE", Severity.HIGH, "fileSequence", "unique", String.valueOf(cur),
                            "Duplicate file sequence " + cur + " for " + type);
                    run.record(r);
                    ctx.raise(name, r, new RecordRef(m.collection, null, null, null, null, null, null, null), null, null);
                    run.exceptionsRaised++;
                } else if (cur != prev + 1) {
                    RuleResult r = RuleResult.fail("INV-SEQUENCE", Severity.HIGH, "fileSequence", String.valueOf(prev + 1),
                            String.valueOf(cur), "File sequence gap for " + type);
                    run.record(r);
                    ctx.raise(name, r, new RecordRef(m.collection, null, null, null, null, null, null, null), null, null);
                    run.exceptionsRaised++;
                } else {
                    run.record(RuleResult.pass("INV-SEQUENCE"));
                }
            }
        });
    }

    static boolean scheduled(ExpectedItem item, LocalDate bd) {
        return item.days == null || item.days.isEmpty() || item.days.contains("ALL")
                || item.days.contains(bd.getDayOfWeek().name());
    }

    static boolean matches(ExpectedItem item, RecordView a, LocalDate bd) {
        if (item.reportType != null && !item.reportType.equals(a.str("reportType"))) return false;
        if (item.processor != null && a.mapped("processorName") && !item.processor.equals(a.str("processorName"))) return false;
        if (item.fileNamePattern != null) {
            String fn = a.str("fileName");
            return fn != null && Pattern.compile(resolvePattern(item.fileNamePattern, bd.plusDays(item.generatedOnDayOffset), bd))
                    .matcher(fn).matches();
        }
        return item.reportType != null;
    }

    /** Replaces {yyyyMMdd}-style tokens with the business date (quoted). */
    static String resolvePattern(String pattern, LocalDate generationDate, LocalDate businessDate) {
        Matcher mt = DATE_TOKEN.matcher(pattern);
        StringBuilder sb = new StringBuilder();
        while (mt.find()) {
            mt.appendReplacement(sb, Matcher.quoteReplacement(Pattern.quote(businessDate.format(DateTimeFormatter.ofPattern(mt.group(1))))));
        }
        mt.appendTail(sb);
        return sb.toString();
    }

    /** Orders hits so the latest generation comes first. */
    private static List<RecordView> latestFirst(List<RecordView> hits, InventoryConfig cfg, ZoneId zone) {
        List<RecordView> sorted = new ArrayList<>(hits);
        sorted.sort((x, y) -> {
            LocalDateTime a = generatedAt(x, zone, cfg.generationTimeFormat);
            LocalDateTime b = generatedAt(y, zone, cfg.generationTimeFormat);
            if (a == null || b == null) return a == null ? (b == null ? 0 : 1) : -1;
            return b.compareTo(a);
        });
        return sorted;
    }

    /** Per-file checks over every actual file: name timestamp, flag vs name, companion files. */
    void fileLevelChecks(List<RecordView> actuals, ModuleName name, ExecutionContext ctx, ModuleRun run, CategoryMapping m,
                         InventoryConfig cfg) {
        Set<String> names = new java.util.HashSet<>();
        actuals.forEach(a -> { if (a.str("fileName") != null) names.add(a.str("fileName")); });
        List<Map<String, Object>> files = new ArrayList<>();
        for (RecordView a : actuals) {
            List<RuleResult> checks = fileChecks(a, cfg, ctx.zone(), names);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("fileName", a.str("fileName"));
            row.put("generationDate", FieldPaths.asString(a.raw("generationDate")));
            row.put("generationTime", FieldPaths.asString(a.raw("generationTime")));
            row.put("fileStatus", a.str("fileStatus"));
            row.put("fileFlag", a.str("fileFlag"));
            row.put("issues", checks.stream().filter(r -> r.outcome().isDefect()).map(r -> r.ruleId() + ": " + r.message()).toList());
            if (files.size() < 2000) files.add(row);
            for (RuleResult r : checks) {
                run.record(r);
                if (r.outcome().isDefect()) {
                    ctx.raise(name, r, new RecordRef(m.collection, a.documentId(), null, null, null, a.str("processorName"), null, null),
                            ExecutionContext.evidence("fileName", a.str("fileName"), "fileFlag", a.str("fileFlag"),
                                    "fileStatus", a.str("fileStatus")), null);
                    run.exceptionsRaised++;
                }
            }
        }
        run.metrics.put("files", files);
    }

    static List<RuleResult> fileChecks(RecordView a, InventoryConfig cfg, ZoneId zone, Set<String> allNames) {
        List<RuleResult> out = new ArrayList<>();
        String fn = a.str("fileName");
        FileNameTimestamp ts = cfg.fileNameTimestamp;
        if (ts != null && ts.regex != null && ts.format != null && fn != null) {
            Matcher mt = Pattern.compile(ts.regex).matcher(fn);
            if (!mt.find()) {
                out.add(RuleResult.notApplicable("INV-NAME-TIMESTAMP", "file name carries no timestamp"));
            } else {
                LocalDateTime generated = generatedAt(a, zone, cfg.generationTimeFormat);
                LocalDateTime inName = parseNameTimestamp(mt.group(1), ts.format);
                boolean dateOnly = !ts.format.contains("H");
                if (inName == null) {
                    out.add(RuleResult.fail("INV-NAME-TIMESTAMP", Severity.MEDIUM, "fileName", "timestamp in " + ts.format,
                            mt.group(1), "File name timestamp cannot be parsed"));
                } else if (generated == null) {
                    out.add(RuleResult.notApplicable("INV-NAME-TIMESTAMP", "generation date/time not available"));
                } else {
                    LocalDateTime gen = generated.withSecond(0).withNano(0);
                    boolean ok = dateOnly ? inName.toLocalDate().equals(gen.toLocalDate())
                            : Math.abs(java.time.Duration.between(inName, gen).toMinutes()) <= ts.toleranceMinutes;
                    out.add(ok ? RuleResult.pass("INV-NAME-TIMESTAMP")
                            : RuleResult.fail("INV-NAME-TIMESTAMP", Severity.MEDIUM, "fileName",
                            (dateOnly ? gen.toLocalDate().toString() : gen + " (+/-" + ts.toleranceMinutes + " min)"),
                            dateOnly ? inName.toLocalDate().toString() : inName.toString(),
                            "Timestamp in file name does not match the generation " + (dateOnly ? "date" : "date/time")));
                }
            }
        }
        if (!cfg.flagNameTokens.isEmpty() && fn != null) {
            String flag = a.str("fileFlag");
            String token = flag == null ? null : cfg.flagNameTokens.get(flag);
            if (token == null) {
                out.add(RuleResult.fail("INV-FLAG-NAME", Severity.MEDIUM, "fileFlag", "one of " + cfg.flagNameTokens.keySet(),
                        String.valueOf(flag), "File flag has no configured name token"));
            } else {
                out.add(fn.contains(token) ? RuleResult.pass("INV-FLAG-NAME")
                        : RuleResult.fail("INV-FLAG-NAME", Severity.HIGH, "fileFlag", "name containing " + token, fn,
                        "File flag " + flag + " does not match the file name"));
            }
        }
        if (!cfg.companionExtensions.isEmpty() && fn != null) {
            String ext = extension(fn);
            for (List<String> group : cfg.companionExtensions) {
                if (!group.contains(ext)) continue;
                String base = fn.substring(0, fn.length() - ext.length());
                List<String> missing = group.stream().filter(x -> !x.equals(ext) && !allNames.contains(base + x))
                        .map(x -> base + x).toList();
                out.add(missing.isEmpty() ? RuleResult.pass("INV-COMPANION")
                        : RuleResult.fail("INV-COMPANION", Severity.HIGH, "fileName", "companions " + group,
                        "missing " + missing, "Companion file(s) " + missing + " not generated for " + fn));
            }
        }
        return out;
    }

    static LocalDateTime parseNameTimestamp(String text, String format) {
        try {
            java.time.temporal.TemporalAccessor t = new java.time.format.DateTimeFormatterBuilder().appendPattern(format)
                    .toFormatter(java.util.Locale.ENGLISH).parse(text);
            LocalDate d = LocalDate.from(t);
            int h = t.isSupported(java.time.temporal.ChronoField.HOUR_OF_DAY) ? t.get(java.time.temporal.ChronoField.HOUR_OF_DAY) : 0;
            int mi = t.isSupported(java.time.temporal.ChronoField.MINUTE_OF_HOUR) ? t.get(java.time.temporal.ChronoField.MINUTE_OF_HOUR) : 0;
            return d.atTime(h, mi);
        } catch (RuntimeException e) {
            return null;
        }
    }

    static String extension(String fn) {
        if (fn == null) return "";
        int i = fn.lastIndexOf('.');
        return i < 0 ? "" : fn.substring(i);
    }

    static LocalDateTime generatedAt(RecordView a, ZoneId zone, String timeFormat) {
        Object t = a.raw("generationTime");
        if (t instanceof Date d) return LocalDateTime.ofInstant(d.toInstant(), zone);
        Object gd = a.raw("generationDate");
        LocalDate date = gd instanceof Date d ? d.toInstant().atZone(zone).toLocalDate()
                : gd instanceof String s && s.length() >= 10 ? LocalDate.parse(s.substring(0, 10)) : null;
        if (t instanceof String s && date != null) {
            try {
                return date.atTime(timeFormat == null ? LocalTime.parse(s.trim())
                        : LocalTime.parse(s.trim(), DateTimeFormatter.ofPattern(timeFormat)));
            } catch (RuntimeException ignored) {
                return null;
            }
        }
        return null;
    }

    private static Long num(Object raw) {
        if (raw instanceof Number n) return n.longValue();
        if (raw instanceof String s) {
            try {
                return Long.parseLong(s.trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    private static String describe(ExpectedItem item, LocalDate bd) {
        return item.name + (item.fileNamePattern != null ? " (" + resolvePattern(item.fileNamePattern, bd, bd) + ")" : "");
    }

    private static String label(ModuleName n) {
        return n == ModuleName.REPORTS ? "report" : "file";
    }

    private static String dep(ModuleName n) {
        return n == ModuleName.REPORTS ? "DEP-06" : "DEP-07";
    }
}
