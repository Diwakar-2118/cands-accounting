package com.fintech.qa.csa.modules.transaction;

import com.fintech.qa.csa.config.PlatformConfig.CategoryMapping;
import com.fintech.qa.csa.config.PlatformConfig.SchemeGroup;
import com.fintech.qa.csa.config.PlatformConfig.TransactionRules;
import com.fintech.qa.csa.config.PlatformConfig.TransactionViewConfig;
import com.fintech.qa.csa.core.FieldPaths;
import com.fintech.qa.csa.core.MoneyReader;
import com.fintech.qa.csa.core.MoneyValue;
import com.fintech.qa.csa.core.RecordView;
import com.fintech.qa.csa.core.RuleOutcome;
import com.fintech.qa.csa.core.RuleResult;
import com.fintech.qa.csa.core.Severity;
import com.fintech.qa.csa.execution.ExecutionContext;
import com.fintech.qa.csa.execution.ExecutionContext.RecordRef;
import com.fintech.qa.csa.execution.ModuleName;
import com.fintech.qa.csa.execution.ModuleRun;
import com.fintech.qa.csa.execution.ValidationModule;
import org.bson.Document;
import org.bson.types.Decimal128;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Module 1 – extracts every transaction for the business date with keyset pagination, evaluates record rules,
 * detects duplicates and MID/name conflicts, and recalculates totals twice (Java stream and MongoDB aggregation).
 */
@Component
public class TransactionModule implements ValidationModule {

    private static final String UNKNOWN = "(missing)";
    public static final String TRANSACTION_RESULTS = "transaction_results";
    /** Scheme label for a transaction no configured group matches – shown as such, never guessed. */
    public static final String UNMAPPED_SCHEME = "Unmapped";

    @Override
    public List<ModuleName> names() {
        return List.of(ModuleName.TRANSACTION);
    }

    @Override
    public ModuleRun run(ModuleName name, ExecutionContext ctx) {
        ModuleRun run = new ModuleRun(ModuleName.TRANSACTION);
        TransactionRules rules = ctx.config().transactionRules;
        if (!ctx.requireSource(run)) return run.finish();
        CategoryMapping m = ctx.requireCategory(rules.sourceCategory, run);
        if (m == null) return run.finish();
        Document filter = ctx.businessDateFilter(m);
        if (filter == null) {
            run.block("Category " + rules.sourceCategory + " has no businessDateField and allowCollectionScan is false");
            return run.finish();
        }

        TransactionRuleEngine engine = new TransactionRuleEngine(rules);
        TransactionViewConfig view = ctx.config().transactionView;
        if (view == null || !view.isConfigured()) {
            run.notes.add("transactionView.schemeGroups not configured – scheme-wise view shows NOT_CONFIGURED");
        }
        Accumulator acc = new Accumulator(rules);

        run.expectedCount = ctx.gateway().count(m.collection, filter);
        run.fetched = ctx.gateway().streamById(m.collection, filter, m.idField, doc -> {
            RecordView v = new RecordView(doc, m);
            acc.addFetched(v);
            String category = v.str("category");
            if (!rules.categoriesInScope.isEmpty() && (category == null || !rules.categoriesInScope.contains(category))) {
                run.skip("category '" + category + "' not in categoriesInScope");
                return;
            }
            List<RuleResult> results;
            try {
                results = new ArrayList<>(engine.evaluate(v));
            } catch (RuntimeException e) {
                results = new ArrayList<>(List.of(RuleResult.error("TXN-EVAL", null, "Evaluation error: " + e.getMessage())));
            }
            results.add(acc.duplicateCheck(v));
            run.recordOutcome(results);
            acc.addProcessed(v, engine, results);
            ctx.storeResult(TRANSACTION_RESULTS, viewRow(v, engine, view));
            RecordRef ref = RecordRef.of(m, doc);
            for (RuleResult r : results) {
                if (r.outcome().isDefect()) {
                    ctx.raise(ModuleName.TRANSACTION, r, ref, evidenceOf(v), null);
                    run.exceptionsRaised++;
                }
            }
        });

        // TXN-015 – completeness of extraction
        if (run.expectedCount != run.fetched) {
            RuleResult r = RuleResult.fail("TXN-015", Severity.CRITICAL, null, String.valueOf(run.expectedCount),
                    String.valueOf(run.fetched), "Records counted in source differ from records extracted");
            run.record(r);
            ctx.raise(ModuleName.TRANSACTION, r, new RecordRef(m.collection, null, null, null, null, null, null, null), null, null);
            run.exceptionsRaised++;
        } else {
            run.record(RuleResult.pass("TXN-015"));
        }

        // TXN-004C – one MID must map to one merchant name
        acc.midNames.forEach((mid, names) -> {
            if (names.size() > 1) {
                RuleResult r = RuleResult.fail("TXN-004C", Severity.MEDIUM, "merchantName", "single name per MID",
                        String.join(" | ", names), "MID " + mid + " is mapped to " + names.size() + " different merchant names");
                run.record(r);
                ctx.raise(ModuleName.TRANSACTION, r, new RecordRef(m.collection, null, null, null, null, null, null, null),
                        ExecutionContext.evidence("mid", mid, "merchantNames", new ArrayList<>(names)), null);
                run.exceptionsRaised++;
            } else {
                run.record(RuleResult.pass("TXN-004C"));
            }
        });

        // TXN-TOTALS – independent recalculation in MongoDB, compared with the Java stream totals
        independentTotals(ctx, m, filter, acc, run);

        run.metrics.putAll(acc.metrics());
        return run.finish();
    }

    private void independentTotals(ExecutionContext ctx, CategoryMapping m, Document filter, Accumulator acc, ModuleRun run) {
        String amountPath = m.path("transactionAmount");
        if (amountPath == null) {
            return;
        }
        String ccyPath = m.path("currency");
        Object groupId = ccyPath == null ? null : "$" + ccyPath;
        List<Document> pipeline = List.of(
                new Document("$match", filter),
                new Document("$group", new Document("_id", groupId)
                        .append("count", new Document("$sum", 1))
                        .append("total", new Document("$sum", new Document("$convert",
                                new Document("input", "$" + amountPath).append("to", "decimal")
                                        .append("onError", null).append("onNull", null))))));
        Map<String, Object> mongoTotals = new TreeMap<>();
        try {
            List<Document> rows = ctx.gateway().aggregate(m.collection, pipeline);
            long mongoCount = 0;
            for (Document row : rows) {
                String ccy = row.get("_id") == null ? UNKNOWN : row.get("_id").toString();
                Object total = row.get("total");
                BigDecimal t = total instanceof Decimal128 d ? d.bigDecimalValue() : BigDecimal.ZERO;
                if (m.minorUnits > 0) {
                    t = t.movePointLeft(m.minorUnits);
                }
                long count = ((Number) row.get("count")).longValue();
                mongoCount += count;
                mongoTotals.put(ccy, Map.of("count", count, "amount", MoneyReader.format(t)));
                BigDecimal javaTotal = acc.fetchedAmountByCcy.getOrDefault(ccy, BigDecimal.ZERO);
                if (javaTotal.compareTo(t) != 0) {
                    RuleResult r = RuleResult.fail("TXN-TOTALS", Severity.CRITICAL, "transactionAmount",
                            "MongoDB $sum " + MoneyReader.format(t) + " " + ccy, MoneyReader.format(javaTotal) + " " + ccy,
                            "Stream total differs from database aggregation total");
                    run.record(r);
                    ctx.raise(ModuleName.TRANSACTION, r, new RecordRef(m.collection, null, null, null, null, null, null, null), null, null);
                    run.exceptionsRaised++;
                } else {
                    run.record(RuleResult.pass("TXN-TOTALS"));
                }
            }
            if (mongoCount != run.fetched) {
                RuleResult r = RuleResult.fail("TXN-TOTALS", Severity.CRITICAL, null, String.valueOf(mongoCount),
                        String.valueOf(run.fetched), "Aggregation record count differs from extracted count");
                run.record(r);
                ctx.raise(ModuleName.TRANSACTION, r, new RecordRef(m.collection, null, null, null, null, null, null, null), null, null);
                run.exceptionsRaised++;
            }
            run.metrics.put("mongoAggregationTotals", mongoTotals);
        } catch (RuntimeException e) {
            run.record(RuleResult.error("TXN-TOTALS", null, "Aggregation failed: " + e.getMessage()));
            run.notes.add("Independent aggregation failed: " + e.getMessage());
        }
    }

    /** Per-transaction row for the scheme / processor view (application database only; no card data). */
    static Document viewRow(RecordView v, TransactionRuleEngine engine, TransactionViewConfig view) {
        MoneyValue amt = v.money("transactionAmount");
        return new Document("transactionId", v.str("transactionId"))
                .append("transactionDate", v.raw("transactionDate") instanceof java.util.Date d ? d.toInstant().toString() : v.str("transactionDate"))
                .append("rrn", v.str("rrn"))
                .append("mid", v.str("mid"))
                .append("merchantName", v.str("merchantName"))
                .append("scheme", schemeOf(v, view))
                .append("processor", v.str("processorName"))
                .append("transactionStatus", v.str("transactionStatus"))
                .append("statusClass", engine.classify(v))
                .append("amount", amt != null && amt.parseable() ? amt.value().toPlainString() : null)
                .append("currency", v.str("currency"));
    }

    /** First configured group whose field holds one of its values; null when the view is not configured. */
    static String schemeOf(RecordView v, TransactionViewConfig view) {
        if (view == null || !view.isConfigured()) return null;
        for (SchemeGroup g : view.schemeGroups) {
            if (!g.isConfigured()) continue;
            String val = v.str(g.field);
            if (val != null && g.values.contains(val)) return g.label;
        }
        return UNMAPPED_SCHEME;
    }

    private static Map<String, Object> evidenceOf(RecordView v) {
        Map<String, Object> e = new LinkedHashMap<>();
        v.mapping().fields.forEach((logical, path) -> {
            Object raw = FieldPaths.get(v.doc(), path);
            if (raw != null) {
                e.put(logical, raw instanceof Decimal128 d ? d.bigDecimalValue().toPlainString() : raw);
            }
        });
        return e;
    }

    // ------------------------------------------------------------------------------------------------

    /** Dataset-level state: duplicates, MID/name map, totals and breakdowns. */
    static final class Accumulator {
        private final TransactionRules rules;
        private final Map<String, String> firstByKey = new HashMap<>();
        final Map<String, TreeSet<String>> midNames = new TreeMap<>();
        final Map<String, BigDecimal> fetchedAmountByCcy = new TreeMap<>();
        private final Map<String, BigDecimal> amountByCcy = new TreeMap<>();
        private final Map<String, BigDecimal> netByCcy = new TreeMap<>();
        private final Map<String, Bucket> byProcessor = new TreeMap<>();
        private final Map<String, Bucket> byPaymentMethod = new TreeMap<>();
        private final Map<String, Bucket> byCategory = new TreeMap<>();
        private final Map<String, Long> statusClasses = new LinkedHashMap<>();
        private long duplicates;
        private long hold;
        private long settled;
        private long unsettled;

        Accumulator(TransactionRules rules) {
            this.rules = rules;
        }

        void addFetched(RecordView v) {
            MoneyValue amt = v.money("transactionAmount");
            if (amt != null && amt.parseable()) {
                fetchedAmountByCcy.merge(ccy(v), amt.value(), BigDecimal::add);
            }
        }

        RuleResult duplicateCheck(RecordView v) {
            List<String> parts = new ArrayList<>();
            for (String f : rules.duplicateKey) {
                String val = v.str(f);
                if (val == null) {
                    return RuleResult.notApplicable("TXN-014", "duplicate key incomplete");
                }
                parts.add(val);
            }
            String key = String.join("|", parts);
            String first = firstByKey.putIfAbsent(key, v.documentId());
            if (first == null) {
                return RuleResult.pass("TXN-014");
            }
            duplicates++;
            return RuleResult.fail("TXN-014", Severity.CRITICAL, String.join("+", rules.duplicateKey), "unique",
                    key, "Duplicate of document " + first);
        }

        void addProcessed(RecordView v, TransactionRuleEngine engine, List<RuleResult> results) {
            boolean failed = results.stream().anyMatch(r -> r.outcome().isDefect());
            MoneyValue amt = v.money("transactionAmount");
            MoneyValue net = v.money("netAmount");
            BigDecimal a = amt != null && amt.parseable() ? amt.value() : null;
            String ccy = ccy(v);
            if (a != null) amountByCcy.merge(ccy, a, BigDecimal::add);
            if (net != null && net.parseable()) netByCcy.merge(ccy, net.value(), BigDecimal::add);
            bucket(byProcessor, v.str("processorName")).add(ccy, a, failed);
            bucket(byPaymentMethod, v.str("paymentMethod")).add(ccy, a, failed);
            String category = v.str("category");
            bucket(byCategory, category).add(ccy, a, failed);
            statusClasses.merge(engine.classify(v), 1L, Long::sum);
            if (engine.isHold(v, category)) hold++;
            String st = v.str("settlementStatus");
            if (st != null && rules.statusClassification != null && rules.statusClassification.settled.contains(st)) settled++;
            else unsettled++;
            String mid = v.str("mid");
            String nm = v.str("merchantName");
            if (mid != null && nm != null) {
                midNames.computeIfAbsent(mid, k -> new TreeSet<>()).add(nm);
            }
        }

        private static String ccy(RecordView v) {
            return Objects.requireNonNullElse(v.str("currency"), UNKNOWN);
        }

        private static Bucket bucket(Map<String, Bucket> map, String key) {
            return map.computeIfAbsent(key == null ? UNKNOWN : key, k -> new Bucket());
        }

        Map<String, Object> metrics() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("totalAmountByCurrency", format(amountByCcy));
            out.put("totalNetAmountByCurrency", format(netByCcy));
            out.put("byProcessor", toMap(byProcessor));
            out.put("byPaymentMethod", toMap(byPaymentMethod));
            out.put("byCategory", toMap(byCategory));
            Map<String, Object> classes = new LinkedHashMap<>(statusClasses);
            classes.put("HOLD", hold);
            classes.put("SETTLED", settled);
            classes.put("UNSETTLED", unsettled);
            out.put("statusClasses", classes);
            out.put("duplicateRecords", duplicates);
            return out;
        }

        private static Map<String, String> format(Map<String, BigDecimal> m) {
            Map<String, String> out = new TreeMap<>();
            m.forEach((k, v) -> out.put(k, MoneyReader.format(v)));
            return out;
        }

        private static Map<String, Object> toMap(Map<String, Bucket> m) {
            Map<String, Object> out = new TreeMap<>();
            m.forEach((k, b) -> out.put(k, Map.of("count", b.count, "failed", b.failed, "amountByCurrency", format(b.amountByCcy))));
            return out;
        }
    }

    static final class Bucket {
        long count;
        long failed;
        final Map<String, BigDecimal> amountByCcy = new TreeMap<>();

        void add(String ccy, BigDecimal amount, boolean isFailed) {
            count++;
            if (isFailed) failed++;
            if (amount != null) amountByCcy.merge(ccy, amount, BigDecimal::add);
        }
    }

    static boolean anyOutcome(List<RuleResult> results, RuleOutcome o) {
        return results.stream().anyMatch(r -> r.outcome() == o);
    }
}
