package com.fintech.qa.csa.modules.utilities;

import com.fintech.qa.csa.config.PlatformConfig.BdfConfig;
import com.fintech.qa.csa.config.PlatformConfig.CategoryMapping;
import com.fintech.qa.csa.config.PlatformConfig.JournalVoucherConfig;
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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.regex.Pattern;

/**
 * C&S Utilities: Journal Voucher (one JV per processed scheme file) and UPI Summary BDF (BDF generated per UPI
 * payout / MSR file). Read-only; every check is driven by configuration and reports NOT_CONFIGURED otherwise.
 */
@Component
public class UtilitiesModule implements ValidationModule {

    private static final int MAX_ROWS = 1000;

    @Override
    public List<ModuleName> names() {
        return List.of(ModuleName.JOURNAL_VOUCHER, ModuleName.UPI_BDF);
    }

    @Override
    public ModuleRun run(ModuleName name, ExecutionContext ctx) {
        return name == ModuleName.JOURNAL_VOUCHER ? journalVoucher(ctx) : bdf(ctx);
    }

    // ------------------------------------------------------------------------------------------------ journal voucher

    ModuleRun journalVoucher(ExecutionContext ctx) {
        ModuleRun run = new ModuleRun(ModuleName.JOURNAL_VOUCHER);
        JournalVoucherConfig cfg = ctx.config().journalVoucher;
        if (cfg == null || cfg.category == null) {
            run.block("Journal voucher category not configured (DEP-14)");
            return run.finish();
        }
        if (!ctx.requireSource(run)) return run.finish();
        CategoryMapping m = ctx.requireCategory(cfg.category, run);
        if (m == null) return run.finish();
        List<RecordView> jvs = load(ctx, run, m, cfg.dayOffset);
        if (jvs == null) return run.finish();

        List<Map<String, Object>> rows = new ArrayList<>();
        Map<String, List<RecordView>> byJvName = new LinkedHashMap<>();
        Map<String, List<RecordView>> byFile = new LinkedHashMap<>();
        long notTriggered = 0, completed = 0;
        for (RecordView jv : jvs) {
            List<RuleResult> results = UtilityRules.journalVoucher(jv, cfg);
            run.recordOutcome(results);
            boolean triggered = UtilityRules.jvTriggered(jv, cfg);
            if (!triggered) notTriggered++;
            if (cfg.completedStatuses.contains(jv.str("jvStatus"))) completed++;
            if (triggered) byJvName.computeIfAbsent(jv.str("jvName"), k -> new ArrayList<>()).add(jv);
            String link = jv.str(cfg.linkField);
            if (link != null) byFile.computeIfAbsent(link, k -> new ArrayList<>()).add(jv);
            raiseAll(ctx, run, ModuleName.JOURNAL_VOUCHER, m, jv, results);
            if (rows.size() < MAX_ROWS) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("jvName", jv.str("jvName"));
                row.put("fileName", jv.str("fileName"));
                row.put("date", FieldPaths.asString(jv.raw("jvDate")));
                row.put("scheme", jv.str("scheme"));
                row.put("status", jv.str("jvStatus"));
                row.put("fileFlag", jv.str("fileFlag"));
                row.put("issues", issues(results));
                rows.add(row);
            }
        }
        // JV name reused for different files
        byJvName.forEach((jvName, list) -> {
            long files = list.stream().map(j -> j.str(cfg.linkField)).distinct().count();
            RuleResult r = files > 1
                    ? RuleResult.fail("JV-DUPLICATE-NAME", Severity.MEDIUM, "jvName", "one file per journal voucher",
                    files + " files: " + list.stream().map(j -> j.str(cfg.linkField)).distinct().toList(),
                    "Journal voucher " + jvName + " is used for " + files + " different files")
                    : RuleResult.pass("JV-DUPLICATE-NAME");
            run.record(r);
            if (r.outcome().isDefect()) raise(ctx, run, ModuleName.JOURNAL_VOUCHER, m, list.get(1), r);
        });
        // more than one JV record for the same file
        byFile.forEach((file, list) -> {
            RuleResult r = list.size() > 1
                    ? RuleResult.fail("JV-DUPLICATE-FILE", Severity.MEDIUM, cfg.linkField, "one journal voucher record",
                    list.size() + " records", "File " + file + " has " + list.size() + " journal voucher records")
                    : RuleResult.pass("JV-DUPLICATE-FILE");
            run.record(r);
            if (r.outcome().isDefect()) raise(ctx, run, ModuleName.JOURNAL_VOUCHER, m, list.get(1), r);
        });
        Map<String, Object> coverage = coverage(ctx, run, ModuleName.JOURNAL_VOUCHER, cfg.sourceFileCategory, cfg.sourceDayOffset,
                cfg.sourceFileNamePattern, cfg.sourceLinkField, byFile.keySet(), "JV-MISSING",
                (file, n) -> "No journal voucher for processed scheme file " + file, "DEP-14");

        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("journalVouchers", jvs.size());
        totals.put("completed", completed);
        totals.put("notCompleted", jvs.size() - completed);
        totals.put("notTriggered", notTriggered);
        run.metrics.put("totals", totals);
        run.metrics.put("coverage", coverage);
        run.metrics.put("rows", rows);
        if (rows.size() >= MAX_ROWS) run.notes.add("Row list truncated to " + MAX_ROWS + "; all records were validated.");
        return run.finish();
    }

    // ------------------------------------------------------------------------------------------------ UPI summary BDF

    ModuleRun bdf(ExecutionContext ctx) {
        ModuleRun run = new ModuleRun(ModuleName.UPI_BDF);
        BdfConfig cfg = ctx.config().upiSummaryBdf;
        if (cfg == null || cfg.category == null) {
            run.block("UPI summary BDF category not configured (DEP-15)");
            return run.finish();
        }
        if (!ctx.requireSource(run)) return run.finish();
        CategoryMapping m = ctx.requireCategory(cfg.category, run);
        if (m == null) return run.finish();
        List<RecordView> recs = load(ctx, run, m, cfg.dayOffset);
        if (recs == null) return run.finish();

        List<Map<String, Object>> rows = new ArrayList<>();
        Map<String, List<RecordView>> byName = new LinkedHashMap<>();
        java.util.Set<String> links = new java.util.HashSet<>();
        long generated = 0;
        for (RecordView r : recs) {
            List<RuleResult> results = UtilityRules.bdf(r, cfg, ctx.zone());
            run.recordOutcome(results);
            if (UtilityRules.bdfGenerated(r, cfg)) generated++;
            if (r.str("fileName") != null) byName.computeIfAbsent(r.str("fileName"), k -> new ArrayList<>()).add(r);
            if (r.str(cfg.linkField) != null) links.add(r.str(cfg.linkField));
            raiseAll(ctx, run, ModuleName.UPI_BDF, m, r, results);
            if (rows.size() < MAX_ROWS) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("fileName", r.str("fileName"));
                row.put("fileDate", FieldPaths.asString(r.raw("fileDate")));
                row.put("processedAt", FieldPaths.asString(r.raw("processedAt")));
                row.put("bdfGenerated", UtilityRules.bdfGenerated(r, cfg));
                row.put("issues", issues(results));
                rows.add(row);
            }
        }
        byName.forEach((fn, list) -> {
            RuleResult r = list.size() > 1
                    ? RuleResult.fail("BDF-DUPLICATE", Severity.MEDIUM, "fileName", "1 record", list.size() + " records",
                    "File " + fn + " appears " + list.size() + " times")
                    : RuleResult.pass("BDF-DUPLICATE");
            run.record(r);
            if (r.outcome().isDefect()) raise(ctx, run, ModuleName.UPI_BDF, m, list.get(1), r);
        });
        Map<String, Object> coverage = coverage(ctx, run, ModuleName.UPI_BDF, cfg.sourceFileCategory, cfg.sourceDayOffset,
                cfg.sourceFileNamePattern, cfg.sourceLinkField, links, "BDF-MISSING",
                (file, n) -> "No BDF record for UPI file " + file, "DEP-15");
        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("files", recs.size());
        totals.put("bdfGenerated", generated);
        totals.put("bdfNotGenerated", recs.size() - generated);
        run.metrics.put("totals", totals);
        run.metrics.put("coverage", coverage);
        run.metrics.put("rows", rows);
        return run.finish();
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private static List<RecordView> load(ExecutionContext ctx, ModuleRun run, CategoryMapping m, int dayOffset) {
        var day = ctx.businessDate().plusDays(dayOffset);
        Document f = ctx.businessDateFilter(m, day, day);
        if (f == null) {
            run.block("Category on " + m.collection + " has no businessDateField and scans are not allowed");
            return null;
        }
        List<RecordView> out = new ArrayList<>();
        run.expectedCount = ctx.gateway().count(m.collection, f);
        run.fetched = ctx.gateway().streamById(m.collection, f, m.idField, d -> out.add(new RecordView(d, m)));
        return out;
    }

    /** Every source file matching the pattern must be linked by at least one record. */
    private static Map<String, Object> coverage(ExecutionContext ctx, ModuleRun run, ModuleName module, String sourceCategory,
                                                int dayOffset, String pattern, String sourceLinkField,
                                                java.util.Set<String> linked, String ruleId,
                                                BiFunction<String, Integer, String> message, String dep) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (sourceCategory == null) {
            run.record(RuleResult.notConfigured(ruleId, "sourceFileCategory"));
            out.put("status", "NOT_CONFIGURED (" + dep + ")");
            return out;
        }
        CategoryMapping sm = ctx.requireCategory(sourceCategory, run);
        if (sm == null) return out;
        var day = ctx.businessDate().plusDays(dayOffset);
        Document f = ctx.businessDateFilter(sm, day, day);
        if (f == null) {
            run.block("Source category " + sourceCategory + " has no businessDateField");
            return out;
        }
        Pattern p = pattern == null ? null : Pattern.compile(pattern);
        List<RecordView> sources = new ArrayList<>();
        ctx.gateway().streamById(sm.collection, f, sm.idField, d -> sources.add(new RecordView(d, sm)));
        long considered = 0, missing = 0;
        for (RecordView s : sources) {
            String key = s.str(sourceLinkField);
            if (key == null || (p != null && !p.matcher(key).matches())) continue;
            considered++;
            if (linked.contains(key)) {
                run.record(RuleResult.pass(ruleId));
            } else {
                missing++;
                RuleResult r = RuleResult.fail(ruleId, Severity.CRITICAL, sourceLinkField, "linked record", "missing",
                        message.apply(key, 0));
                run.record(r);
                ctx.raise(module, r, new RecordRef(sm.collection, s.documentId(), null, null, null, null, null, null),
                        ExecutionContext.evidence("sourceFile", key, "sourceStatus", s.str("fileStatus")), null);
                run.exceptionsRaised++;
            }
        }
        out.put("sourceCategory", sourceCategory);
        out.put("sourceFiles", considered);
        out.put("covered", considered - missing);
        out.put("missing", missing);
        return out;
    }

    private static void raiseAll(ExecutionContext ctx, ModuleRun run, ModuleName module, CategoryMapping m, RecordView r,
                                 List<RuleResult> results) {
        for (RuleResult x : results) if (x.outcome().isDefect()) raise(ctx, run, module, m, r, x);
    }

    private static void raise(ExecutionContext ctx, ModuleRun run, ModuleName module, CategoryMapping m, RecordView r, RuleResult x) {
        ctx.raise(module, x, new RecordRef(m.collection, r.documentId(), null, null, null, null, null, null),
                ExecutionContext.evidence("fileName", r.str("fileName"), "jvName", r.str("jvName"), "status",
                        r.str("jvStatus"), "fileFlag", r.str("fileFlag"), "scheme", r.str("scheme")), null);
        run.exceptionsRaised++;
    }

    private static List<String> issues(List<RuleResult> results) {
        return results.stream().filter(r -> r.outcome().isDefect()).map(r -> r.ruleId() + ": " + r.message()).toList();
    }
}
