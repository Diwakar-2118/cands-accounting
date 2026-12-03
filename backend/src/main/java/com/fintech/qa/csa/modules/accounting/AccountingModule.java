package com.fintech.qa.csa.modules.accounting;

import com.fintech.qa.csa.config.PlatformConfig.AccountingConfig;
import com.fintech.qa.csa.config.PlatformConfig.CategoryMapping;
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
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Module 7 – read-only accounting validation. Never generates or posts entries.
 */
@Component
public class AccountingModule implements ValidationModule {

    public static final String ACCOUNTING_RESULTS = "accounting_results";

    @Override
    public List<ModuleName> names() {
        return List.of(ModuleName.ACCOUNTING);
    }

    @Override
    public ModuleRun run(ModuleName name, ExecutionContext ctx) {
        ModuleRun run = new ModuleRun(ModuleName.ACCOUNTING);
        AccountingConfig cfg = ctx.config().accounting;
        AccountingEngine engine = new AccountingEngine(ctx.config().ttCodeMaster, cfg);
        if (!engine.isConfigured()) {
            run.block("TT code master is empty – accounting cannot be validated (DEP-05)");
        }
        if (!ctx.requireSource(run)) return run.finish();
        CategoryMapping tm = ctx.requireCategory(cfg.transactionCategory, run);
        CategoryMapping am = ctx.requireCategory(cfg.entryCategory, run);
        if (tm == null || am == null) return run.finish();

        Document tf = ctx.businessDateFilter(tm);
        Document af = ctx.businessDateFilter(am, ctx.businessDate().plusDays(cfg.entryDateWindowFromDays),
                ctx.businessDate().plusDays(cfg.entryDateWindowToDays));
        if (tf == null || af == null) {
            run.block("Transaction or accounting category has no businessDateField and scans are not allowed");
            return run.finish();
        }

        // Load accounting entries for the window, grouped by transaction reference.
        Map<String, List<RecordView>> entriesByTxn = new HashMap<>();
        List<RecordView> unreferenced = new ArrayList<>();
        GeneralLedger gl = new GeneralLedger();
        LedgerStatement ledgerStatement = new LedgerStatement(cfg.descriptionField);
        long expectedEntries = ctx.gateway().count(am.collection, af);
        long fetchedEntries = ctx.gateway().streamById(am.collection, af, am.idField, d -> {
            RecordView e = new RecordView(d, am);
            gl.post(e);
            ledgerStatement.post(e);
            String ref = e.str("transactionId");
            if (ref == null) unreferenced.add(e);
            else entriesByTxn.computeIfAbsent(ref, k -> new ArrayList<>()).add(e);
        });
        if (expectedEntries != fetchedEntries) {
            run.block("Accounting entries: counted " + expectedEntries + " but fetched " + fetchedEntries);
        }

        Set<String> seenTxn = new HashSet<>();
        long[] eligible = {0};
        long[] completed = {0};
        long[] pending = {0};
        long[] failed = {0};
        run.expectedCount = ctx.gateway().count(tm.collection, tf);
        run.fetched = ctx.gateway().streamById(tm.collection, tf, tm.idField, d -> {
            RecordView txn = new RecordView(d, tm);
            String id = txn.str("transactionId");
            if (id == null) {
                run.skip("transaction without transactionId (reported by TXN-001)");
                return;
            }
            seenTxn.add(id);
            List<RecordView> entries = entriesByTxn.getOrDefault(id, List.of());
            AccountingEngine.Outcome o = engine.evaluate(txn, entries);
            run.recordOutcome(o.results());
            if (o.eligible()) eligible[0]++;
            boolean defect = o.results().stream().anyMatch(r -> r.outcome().isDefect());
            boolean missing = o.results().stream().anyMatch(r -> r.ruleId().equals("ACC-MISSING") && r.outcome().isDefect());
            if (o.eligible()) {
                if (!defect && !entries.isEmpty()) completed[0]++;
                else if (missing && entries.isEmpty()) pending[0]++;
                else if (defect) failed[0]++;
            }
            RecordRef ref = RecordRef.of(tm, d);
            for (RuleResult r : o.results()) {
                if (r.outcome().isDefect()) {
                    ctx.raise(ModuleName.ACCOUNTING, r, ref, ExecutionContext.evidence(
                            "expected", o.expected(), "actual", o.actual()), ruleSource(o));
                    run.exceptionsRaised++;
                }
            }
            if (o.eligible() || !entries.isEmpty()) {
                ctx.storeResult(ACCOUNTING_RESULTS, new Document("transactionId", id)
                        .append("eligible", o.eligible()).append("defect", defect).append("entries", entries.size())
                        .append("expected", o.expected()).append("actual", o.actual()));
            }
        });

        // Orphan entries: reference a transaction outside this business date → look it up before flagging.
        List<String> orphanRefs = entriesByTxn.keySet().stream().filter(k -> !seenTxn.contains(k)).toList();
        Set<String> existElsewhere = new HashSet<>();
        String txnIdPath = tm.path("transactionId");
        for (int i = 0; i < orphanRefs.size(); i += 500) {
            List<String> chunk = orphanRefs.subList(i, Math.min(orphanRefs.size(), i + 500));
            ctx.gateway().find(tm.collection, new Document(txnIdPath, new Document("$in", chunk)), chunk.size() * 2)
                    .forEach(doc -> existElsewhere.add(new RecordView(doc, tm).str("transactionId")));
        }
        for (String ref : orphanRefs) {
            if (existElsewhere.contains(ref)) {
                run.record(RuleResult.notApplicable("ACC-ORPHAN", "transaction belongs to another business date"));
                continue;
            }
            for (RecordView e : entriesByTxn.get(ref)) {
                raiseEntry(ctx, run, am, e, RuleResult.fail("ACC-ORPHAN", Severity.HIGH, "transactionId",
                        "existing C&S transaction", ref, "Accounting entry references an unknown transaction"));
            }
        }
        for (RecordView e : unreferenced) {
            raiseEntry(ctx, run, am, e, RuleResult.fail("ACC-ORPHAN", Severity.HIGH, "transactionId", "present", "missing",
                    "Accounting entry without transaction reference"));
        }

        // ACC-BALANCE – double entry: total debits must equal total credits across all entries read
        RuleResult balance = gl.balanceCheck();
        run.record(balance);
        if (balance.outcome().isDefect()) {
            ctx.raise(ModuleName.ACCOUNTING, balance, new RecordRef(am.collection, null, null, null, null, null, null, null),
                    ExecutionContext.evidence("generalLedger", gl.rows(), "unbalancedEntries", gl.unbalancedEntries()), null);
            run.exceptionsRaised++;
        }

        // ACC-LEDGER-ROLLFORWARD / ACC-LEDGER-OPENING – per-ledger statement against stored daily balances
        List<Map<String, Object>> statements = ledgerChecks(ctx, run, cfg, ledgerStatement);

        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("ledgerStatements", statements);
        metrics.put("generalLedger", gl.rows());
        metrics.put("generalLedgerTotals", gl.totals());
        metrics.put("eligibleTransactions", eligible[0]);
        metrics.put("accountingCompleted", completed[0]);
        metrics.put("accountingPending", pending[0]);
        metrics.put("accountingFailed", failed[0]);
        metrics.put("entriesFetched", fetchedEntries);
        metrics.put("orphanReferences", orphanRefs.size() - existElsewhere.size());
        run.metrics.putAll(metrics);
        run.notes.add("Accounting entries are only read; this platform never generates, modifies or posts entries.");
        return run.finish();
    }

    private static void raiseEntry(ExecutionContext ctx, ModuleRun run, CategoryMapping am, RecordView e, RuleResult r) {
        run.record(r);
        ctx.raise(ModuleName.ACCOUNTING, r, new RecordRef(am.collection, e.documentId(), e.str("transactionId"), e.str("rrn"),
                null, null, null, null), ExecutionContext.evidence("entry", AccountingEngine.entryView(e)), null);
        run.exceptionsRaised++;
    }

    private List<Map<String, Object>> ledgerChecks(ExecutionContext ctx, ModuleRun run, AccountingConfig cfg, LedgerStatement ls) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (cfg.ledgerBalanceCategory == null) {
            run.record(RuleResult.notConfigured("ACC-LEDGER-ROLLFORWARD", "accounting.ledgerBalanceCategory"));
            for (String ledger : ls.ledgerNames()) out.add(ls.statement(ledger, null));
            return out;
        }
        CategoryMapping bm = ctx.requireCategory(cfg.ledgerBalanceCategory, run);
        if (bm == null) return out;
        Map<String, LedgerStatement.Balance> today = balances(ctx, bm, ctx.businessDate());
        Map<String, LedgerStatement.Balance> previous = balances(ctx, bm, ctx.businessDate().minusDays(1));
        if (today == null || previous == null) {
            run.block("Ledger balance category has no businessDateField");
            return out;
        }
        for (String ledger : ls.ledgerNames()) {
            LedgerStatement.Balance t = today.get(ledger);
            out.add(ls.statement(ledger, t));
            for (RuleResult r : List.of(ls.rollForward(ledger, t), LedgerStatement.continuity(ledger, t, previous.get(ledger)))) {
                run.record(r);
                if (r.outcome().isDefect()) {
                    ctx.raise(ModuleName.ACCOUNTING, r, new RecordRef(bm.collection, null, null, null, null, null, null, null),
                            ExecutionContext.evidence("ledger", ledger, "statement", out.get(out.size() - 1)), null);
                    run.exceptionsRaised++;
                }
            }
        }
        return out;
    }

    private static Map<String, LedgerStatement.Balance> balances(ExecutionContext ctx, CategoryMapping bm, java.time.LocalDate day) {
        Document f = ctx.businessDateFilter(bm, day, day);
        if (f == null) return null;
        Map<String, LedgerStatement.Balance> out = new HashMap<>();
        ctx.gateway().streamById(bm.collection, f, bm.idField, d -> {
            RecordView r = new RecordView(d, bm);
            if (r.str("ledgerName") != null) {
                out.put(r.str("ledgerName"), new LedgerStatement.Balance(
                        LedgerStatement.readBalance(r, "openingBalance", "openingSide"),
                        LedgerStatement.readBalance(r, "closingBalance", "closingSide")));
            }
        });
        return out;
    }

    private static String ruleSource(AccountingEngine.Outcome o) {
        return o.expected().stream().map(m -> String.valueOf(m.get("source"))).distinct()
                .reduce((a, b) -> a + "; " + b).orElse(null);
    }
}
