package com.fintech.qa.csa.dashboard;

import com.fintech.qa.csa.config.PlatformConfig;
import com.fintech.qa.csa.config.PlatformConfig.CategoryMapping;
import com.fintech.qa.csa.config.PlatformConfigLoader;
import com.fintech.qa.csa.core.Masking;
import com.fintech.qa.csa.core.RecordView;
import com.fintech.qa.csa.dependency.DependencyRegisterService;
import com.fintech.qa.csa.exception.ExceptionRecord;
import com.fintech.qa.csa.exception.ExceptionService;
import com.fintech.qa.csa.execution.Execution;
import com.fintech.qa.csa.execution.ExecutionService;
import com.fintech.qa.csa.execution.ModuleName;
import com.fintech.qa.csa.execution.ModuleRun;
import com.fintech.qa.csa.modules.accounting.AccountingModule;
import com.fintech.qa.csa.modules.recon.ReconModule;
import com.fintech.qa.csa.modules.transaction.TransactionRuleEngine;
import com.fintech.qa.csa.source.ReadOnlyMongoGateway;
import org.bson.Document;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Dashboard KPIs and the transaction lifecycle drill-down. Every figure comes from a stored execution or a live
 * read-only query; when a module did not run or is not configured the KPI is null with a reason.
 */
@Service
public class DashboardService {

    static final Map<String, List<ModuleName>> STAGES = new LinkedHashMap<>();

    static {
        STAGES.put("CS", List.of(ModuleName.TRANSACTION));
        STAGES.put("AUTHORIZATION", List.of(ModuleName.AUTH_CLEARING, ModuleName.SCHEME_SPEC));
        STAGES.put("CLEARING", List.of(ModuleName.AUTH_CLEARING, ModuleName.SCHEME_SPEC));
        STAGES.put("FILE_PROCESSING", List.of(ModuleName.INCOMING_FILES, ModuleName.OUTGOING_FILES, ModuleName.OUTGOING_FILE_DATA));
        STAGES.put("RECONCILIATION", List.of(ModuleName.RECONCILIATION));
        STAGES.put("ACCOUNTING", List.of(ModuleName.ACCOUNTING));
        STAGES.put("SETTLEMENT", List.of(ModuleName.SETTLEMENT));
    }

    private final ExecutionService executions;
    private final ExceptionService exceptions;
    private final PlatformConfigLoader config;
    private final ReadOnlyMongoGateway gateway;
    private final DependencyRegisterService dependencies;

    public DashboardService(ExecutionService executions, ExceptionService exceptions, PlatformConfigLoader config,
                            ReadOnlyMongoGateway gateway, DependencyRegisterService dependencies) {
        this.executions = executions;
        this.exceptions = exceptions;
        this.config = config;
        this.gateway = gateway;
        this.dependencies = dependencies;
    }

    public Map<String, Object> overview(String executionId) {
        Execution e = executionId == null ? executions.latest() : executions.get(executionId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("configLabel", config.get().label);
        out.put("source", gateway.status());
        out.put("dependencies", dependencies.register());
        if (e == null) {
            out.put("execution", null);
            out.put("message", "No execution has been run yet. KPIs are shown only from real executions.");
            return out;
        }
        out.put("execution", summary(e));
        Map<String, Object> k = new LinkedHashMap<>();
        ModuleRun txn = e.module(ModuleName.TRANSACTION);
        k.put("totalTransactions", kpi(txn, txn == null ? null : txn.fetched));
        k.put("totalAmountByCurrency", kpi(txn, txn == null ? null : txn.metrics.get("totalAmountByCurrency")));
        k.put("duplicateTransactions", kpi(txn, txn == null ? null : txn.metrics.get("duplicateRecords")));
        ModuleRun rep = e.module(ModuleName.REPORTS);
        Map<String, Object> rt = totals(rep);
        k.put("expectedReports", kpi(rep, rt.get("expected")));
        k.put("reportsGenerated", kpi(rep, rt.get("generated")));
        k.put("missingReports", kpi(rep, rt.get("missing")));
        ModuleRun in = e.module(ModuleName.INCOMING_FILES);
        ModuleRun outF = e.module(ModuleName.OUTGOING_FILES);
        k.put("incomingFiles", kpi(in, in == null ? null : in.fetched));
        k.put("outgoingFiles", kpi(outF, outF == null ? null : outF.fetched));
        k.put("filesProcessed", kpi(in, sum(totals(in).get("processed"), totals(outF).get("processed"))));
        k.put("filesFailed", kpi(in, sum(totals(in).get("failed"), totals(outF).get("failed"))));
        ModuleRun rec = e.module(ModuleName.RECONCILIATION);
        k.put("matchedTransactions", kpi(rec, pairCount(rec, "MATCHED")));
        k.put("unmatchedTransactions", kpi(rec, sum(pairCount(rec, "MISSING_IN_RIGHT"), pairCount(rec, "MISSING_IN_LEFT"))));
        ModuleRun acc = e.module(ModuleName.ACCOUNTING);
        k.put("accountingCompleted", kpi(acc, acc == null ? null : acc.metrics.get("accountingCompleted")));
        k.put("accountingPending", kpi(acc, acc == null ? null : acc.metrics.get("accountingPending")));
        k.put("accountingFailed", kpi(acc, acc == null ? null : acc.metrics.get("accountingFailed")));
        ModuleRun set = e.module(ModuleName.SETTLEMENT);
        k.put("settlementCompleted", kpi(set, pairCount(set, "MATCHED")));
        k.put("settlementPending", kpi(set, sum(pairCount(set, "PENDING"), pairCount(set, "MISSING_IN_RIGHT"))));
        ModuleRun jv = e.module(ModuleName.JOURNAL_VOUCHER);
        k.put("jvNotTriggered", kpi(jv, totals(jv).get("notTriggered")));
        k.put("jvNotCompleted", kpi(jv, totals(jv).get("notCompleted")));
        ModuleRun bdf = e.module(ModuleName.UPI_BDF);
        k.put("bdfNotGenerated", kpi(bdf, totals(bdf).get("bdfNotGenerated")));
        ModuleRun ofd = e.module(ModuleName.OUTGOING_FILE_DATA);
        k.put("outgoingRecordsMissing", kpi(ofd, pairCount(ofd, "MISSING_IN_RIGHT")));
        out.put("kpis", k);
        out.put("headline", headline(e, txn, rec, acc, rep));
        out.put("byProcessor", txn == null ? null : txn.metrics.get("byProcessor"));
        out.put("byPaymentMethod", txn == null ? null : txn.metrics.get("byPaymentMethod"));
        out.put("byCategory", txn == null ? null : txn.metrics.get("byCategory"));
        out.put("statusClasses", txn == null ? null : txn.metrics.get("statusClasses"));
        out.put("exceptionsBySeverity", exceptions.countBy(e.id, "severity"));
        out.put("exceptionsByModule", exceptions.countBy(e.id, "module"));
        out.put("exceptionsByProcessor", exceptions.countBy(e.id, "processor"));
        out.put("queryFailures", gateway.recentFailures());
        return out;
    }

    public static Map<String, Object> summary(Execution e) {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("id", e.id);
        s.put("businessDate", e.businessDate);
        s.put("status", e.status);
        s.put("trigger", e.trigger);
        s.put("environment", e.environment);
        s.put("triggeredBy", e.triggeredBy);
        s.put("dataSource", e.dataSource);
        s.put("configLabel", e.configLabel);
        s.put("startedAt", e.startedAt);
        s.put("endedAt", e.endedAt);
        s.put("totalFetched", e.totalFetched());
        s.put("totalProcessed", e.totalProcessed());
        s.put("totalSkipped", e.totalSkipped());
        s.put("totalPassed", e.totalPassed());
        s.put("totalFailed", e.totalFailed());
        s.put("completenessHolds", e.totalFetched() == e.totalProcessed() + e.totalSkipped());
        List<Map<String, Object>> mods = new ArrayList<>();
        for (ModuleRun m : e.modules) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("module", m.module);
            r.put("status", m.status);
            r.put("fetched", m.fetched);
            r.put("processed", m.processed);
            r.put("skipped", m.skipped);
            r.put("passed", m.recordsPassed);
            r.put("failed", m.recordsFailed);
            r.put("exceptions", m.exceptionsRaised);
            r.put("blockingIssues", m.blockingIssues);
            mods.add(r);
        }
        s.put("modules", mods);
        return s;
    }

    /** Headline cards: rates computed only from real counts; null (shown as "—") when a module did not run. */
    private Map<String, Object> headline(Execution e, ModuleRun txn, ModuleRun rec, ModuleRun acc, ModuleRun rep) {
        Map<String, Object> h = new LinkedHashMap<>();
        Map<?, ?> classes = txn == null || !(txn.metrics.get("statusClasses") instanceof Map<?, ?> m) ? null : m;
        Long approved = classes == null ? null : num(classes.get("SUCCESS"));
        Long failed = classes == null ? null : num(classes.get("FAILED"));
        Long pending = classes == null ? null : num(classes.get("PENDING"));
        h.put("approved", kpi(txn, approved));
        h.put("declined", kpi(txn, failed));
        h.put("inFlight", kpi(txn, pending));
        h.put("approvalRate", kpi(txn, rate(approved, sum(approved, sum(failed, pending)))));
        Long matched = pairCount(rec, "MATCHED");
        Long unmatched = sum(pairCount(rec, "MISSING_IN_RIGHT"), pairCount(rec, "MISSING_IN_LEFT"));
        h.put("reconMatchRate", kpi(rec, rate(matched, sum(matched, unmatched))));
        Long accDone = acc == null ? null : num(acc.metrics.get("accountingCompleted"));
        Long accPending = acc == null ? null : num(acc.metrics.get("accountingPending"));
        Long accFailed = acc == null ? null : num(acc.metrics.get("accountingFailed"));
        h.put("accountingCoverage", kpi(acc, rate(accDone, sum(accDone, sum(accPending, accFailed)))));
        Map<String, Object> rt = totals(rep);
        h.put("reportCompletion", kpi(rep, rate(num(rt.get("generated")), num(rt.get("expected")))));
        Map<String, Long> sev = exceptions.countBy(e.id, "severity");
        Map<String, Long> st = exceptions.countBy(e.id, "status");
        long total = sev.values().stream().mapToLong(Long::longValue).sum();
        h.put("exceptionsTotal", Map.of("value", total));
        h.put("exceptionsCritical", Map.of("value", sev.getOrDefault("CRITICAL", 0L) + sev.getOrDefault("HIGH", 0L)));
        h.put("exceptionsOpen", Map.of("value", st.getOrDefault("OPEN", 0L)));
        long passed = e.modules.stream().filter(m -> "SUCCESS".equals(String.valueOf(m.status))).count();
        h.put("modulesPassing", Map.of("value", passed + " / " + e.modules.size()));
        return h;
    }

    private static Long num(Object o) {
        return o instanceof Number n ? n.longValue() : null;
    }

    /** "97.4%"; null when either side is unknown or the denominator is zero. */
    private static String rate(Long part, Long whole) {
        if (part == null || whole == null || whole == 0) return null;
        return java.math.BigDecimal.valueOf(part * 100.0 / whole).setScale(1, java.math.RoundingMode.HALF_UP).toPlainString() + "%";
    }

    private static Map<String, Object> kpi(ModuleRun run, Object value) {
        Map<String, Object> k = new LinkedHashMap<>();
        if (run == null) {
            k.put("value", null);
            k.put("reason", "Module not run in this execution");
            return k;
        }
        k.put("value", value);
        k.put("moduleStatus", run.status);
        if (!run.blockingIssues.isEmpty()) {
            k.put("reason", run.blockingIssues.get(0));
        }
        return k;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> totals(ModuleRun run) {
        if (run == null || !(run.metrics.get("totals") instanceof Map)) return Map.of();
        return (Map<String, Object>) run.metrics.get("totals");
    }

    @SuppressWarnings("unchecked")
    private static Long pairCount(ModuleRun run, String code) {
        if (run == null || !(run.metrics.get("pairs") instanceof Map<?, ?> pairs) || pairs.isEmpty()) return null;
        long n = 0;
        for (Object p : pairs.values()) {
            if (p instanceof Map<?, ?> pm && pm.get("counts") instanceof Map<?, ?> counts && counts.get(code) instanceof Number num) {
                n += num.longValue();
            }
        }
        return n;
    }

    private static Long sum(Object a, Object b) {
        if (a == null && b == null) return null;
        return (a instanceof Number x ? x.longValue() : 0) + (b instanceof Number y ? y.longValue() : 0);
    }

    // ---------------------------------------------------------------------------------------- lifecycle

    public Map<String, Object> lifecycle(String transactionRef, String executionId) {
        PlatformConfig c = config.get();
        Execution e = executionId == null ? executions.latest() : executions.get(executionId);
        String lookup = c.lifecycle.lookupField == null ? "transactionId" : c.lifecycle.lookupField;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("transactionRef", transactionRef);
        out.put("lookupField", lookup);
        out.put("executionId", e == null ? null : e.id);

        List<ExceptionRecord> exc = e == null ? List.of()
                : exceptions.all(new ExceptionService.Filter(e.id, null, null, null, null, null, transactionRef, null, null, null), 500);
        out.put("exceptions", exc);

        String statusClass = null;
        String txnCategory = null;
        List<Map<String, Object>> stages = new ArrayList<>();
        for (Map.Entry<String, List<ModuleName>> stage : STAGES.entrySet()) {
            Map<String, Object> s = new LinkedHashMap<>();
            s.put("stage", stage.getKey());
            List<String> categories = stage.getKey().equals("CS")
                    ? List.of(c.transactionRules.sourceCategory)
                    : c.lifecycle.stageCategories.getOrDefault(stage.getKey(), List.of());
            List<Map<String, Object>> evidence = new ArrayList<>();
            List<String> notes = new ArrayList<>();
            boolean searched = false;
            for (String cat : categories) {
                CategoryMapping m = c.categories.get(cat);
                if (m == null || !m.isConfigured()) {
                    notes.add(cat + " not mapped");
                    continue;
                }
                String path = m.path(lookup);
                if (path == null) {
                    notes.add(cat + " does not map " + lookup);
                    continue;
                }
                if (!gateway.isConfigured()) {
                    notes.add("source not configured");
                    continue;
                }
                searched = true;
                try {
                    for (Document d : gateway.find(m.collection, new Document(path, transactionRef), 5)) {
                        Map<String, Object> ev = new LinkedHashMap<>();
                        ev.put("category", cat);
                        ev.put("collection", m.collection);
                        ev.put("document", Masking.sanitize(d));
                        evidence.add(ev);
                        if (stage.getKey().equals("CS") && statusClass == null) {
                            RecordView rv = new RecordView(d, m);
                            statusClass = new TransactionRuleEngine(c.transactionRules).classify(rv);
                            txnCategory = rv.str("category");
                        }
                    }
                } catch (RuntimeException ex) {
                    notes.add(cat + ": query failed – " + ex.getMessage());
                }
            }
            List<ExceptionRecord> stageExc = exc.stream().filter(x -> stage.getValue().contains(x.module)).toList();
            String status;
            List<String> applies = c.lifecycle.stageAppliesToCategories.get(stage.getKey());
            if (applies != null && txnCategory != null && !applies.contains(txnCategory)) {
                status = "NOT_APPLICABLE";
                notes.add("Stage does not apply to category " + txnCategory);
            } else if (!searched) {
                status = "NOT_CONFIGURED";
            } else if (!stage.getKey().equals("CS") && statusClass != null
                    && c.lifecycle.skipDownstreamForStatusClasses.contains(statusClass)) {
                status = "NOT_APPLICABLE";
                notes.add("Transaction status class " + statusClass + " – downstream stage not expected");
            } else if (!stageExc.isEmpty()) {
                status = "FAIL";
            } else if (evidence.isEmpty()) {
                status = "MISSING";
            } else {
                status = "PASS";
            }
            s.put("status", status);
            s.put("exceptionCount", stageExc.size());
            s.put("evidence", evidence);
            s.put("notes", notes);
            stages.add(s);
        }
        out.put("statusClass", statusClass);
        out.put("stages", stages);
        boolean complete = stages.stream().allMatch(s -> "PASS".equals(s.get("status")) || "NOT_APPLICABLE".equals(s.get("status")));
        out.put("endToEndComplete", complete);
        if (e != null) {
            out.put("matchResults", executions.detailedResults(ReconModule.MATCH_RESULTS, e.id, "transactionRef", transactionRef, 50));
            out.put("accountingResult", executions.detailedResults(AccountingModule.ACCOUNTING_RESULTS, e.id, "transactionId", transactionRef, 5));
        }
        return out;
    }
}
