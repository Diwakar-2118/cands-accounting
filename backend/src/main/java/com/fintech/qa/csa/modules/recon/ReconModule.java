package com.fintech.qa.csa.modules.recon;

import com.fintech.qa.csa.config.PlatformConfig.CategoryMapping;
import com.fintech.qa.csa.config.PlatformConfig.ReconPairConfig;
import com.fintech.qa.csa.config.PlatformConfig.ReconSide;
import com.fintech.qa.csa.core.MoneyReader;
import com.fintech.qa.csa.core.MoneyValue;
import com.fintech.qa.csa.core.RecordView;
import com.fintech.qa.csa.core.RuleResult;
import com.fintech.qa.csa.core.Severity;
import com.fintech.qa.csa.execution.ExecutionContext;
import com.fintech.qa.csa.execution.ExecutionContext.RecordRef;
import com.fintech.qa.csa.execution.ModuleName;
import com.fintech.qa.csa.execution.ModuleRun;
import com.fintech.qa.csa.execution.ValidationModule;
import com.fintech.qa.csa.modules.recon.Reconciler.Code;
import com.fintech.qa.csa.modules.recon.Reconciler.Item;
import com.fintech.qa.csa.modules.recon.Reconciler.Match;
import org.bson.Document;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Module 6 (file/transaction reconciliation), Module 3 (authorization ↔ clearing) and the reconciliation parts of
 * Module 8 – all driven by configured reconciliation pairs.
 */
@Component
public class ReconModule implements ValidationModule {

    public static final String MATCH_RESULTS = "match_results";

    @Override
    public List<ModuleName> names() {
        return List.of(ModuleName.RECONCILIATION, ModuleName.AUTH_CLEARING, ModuleName.SETTLEMENT, ModuleName.OUTGOING_FILE_DATA);
    }

    @Override
    public ModuleRun run(ModuleName name, ExecutionContext ctx) {
        ModuleRun run = new ModuleRun(name);
        List<ReconPairConfig> pairs = ctx.config().reconciliationPairs.stream()
                .filter(p -> name.name().equals(p.module)).toList();
        if (pairs.isEmpty()) {
            run.block("No reconciliation pairs configured for " + name + " (" + switch (name) {
                case AUTH_CLEARING -> "DEP-08, DEP-03/04";
                case SETTLEMENT -> "DEP-09";
                case OUTGOING_FILE_DATA -> "DEP-16";
                default -> "DEP-08";
            } + ")");
            return run.finish();
        }
        if (!ctx.requireSource(run)) return run.finish();

        Map<String, Object> pairMetrics = new LinkedHashMap<>();
        Set<String> failedRecords = new HashSet<>();
        for (ReconPairConfig pair : pairs) {
            try {
                pairMetrics.put(pair.name, runPair(pair, name, ctx, run, failedRecords));
            } catch (RuntimeException e) {
                run.block("Pair " + pair.name + " failed: " + e.getMessage());
            }
        }
        run.metrics.put("pairs", pairMetrics);
        if (name == ModuleName.OUTGOING_FILE_DATA) {
            run.metrics.put("fileControl", OutgoingFileControl.check(ctx, run));
            run.notes.add("Field-level content of IPM / Base II records (positions, lengths, values) needs the scheme "
                    + "specifications (DEP-03 / DEP-04) and is validated by SCHEME_SPEC once they are supplied.");
        }
        if (name == ModuleName.SETTLEMENT) {
            run.notes.add("Settlement amount, MDR, fee and tax recomputation rules are pending DEP-09; "
                    + "only configured settlement reconciliation pairs are evaluated.");
            if (ctx.config().settlement.isEmpty()) {
                run.block("Settlement fee / tax / hold / reserve rules not configured (DEP-09)");
            }
        }
        run.recordsFailed = failedRecords.size();
        run.recordsPassed = run.processed - run.recordsFailed;
        return run.finish();
    }

    private Map<String, Object> runPair(ReconPairConfig pair, ModuleName module, ExecutionContext ctx, ModuleRun run,
                                        Set<String> failedRecords) {
        CategoryMapping lm = ctx.requireCategory(pair.left.category, run);
        CategoryMapping rm = ctx.requireCategory(pair.right.category, run);
        if (lm == null || rm == null) {
            return Map.of("status", "NOT_CONFIGURED");
        }
        if (pair.left.keyFields.isEmpty() || pair.right.keyFields.isEmpty()
                || pair.left.keyFields.size() != pair.right.keyFields.size()) {
            run.block("Pair " + pair.name + ": key fields missing or of different length");
            return Map.of("status", "NOT_CONFIGURED");
        }
        LocalDate bd = ctx.businessDate();
        Document lf = ctx.businessDateFilter(lm, bd, bd);
        Document rf = ctx.businessDateFilter(rm, bd.plusDays(pair.rightDateOffsetFromDays), bd.plusDays(pair.rightDateOffsetToDays));
        if (lf == null || rf == null) {
            run.block("Pair " + pair.name + ": a category has no businessDateField and scans are not allowed");
            return Map.of("status", "NOT_CONFIGURED");
        }
        List<Item> left = load(ctx, pair, pair.left, lm, lf, run, failedRecords, module);
        List<Item> right = load(ctx, pair, pair.right, rm, rf, run, failedRecords, module);

        Reconciler reconciler = new Reconciler(new BigDecimal(pair.amountTolerance == null ? "0" : pair.amountTolerance),
                pair.lifecycle, pair.left.debitValues, pair.left.creditValues, pair.right.debitValues, pair.right.creditValues);
        Reconciler.Result res = reconciler.reconcile(left, right, bd);

        String leftLabel = label(pair.left);
        String rightLabel = label(pair.right);
        for (Match m : res.matches) {
            String ruleId = "RC-" + m.code().name();
            if (m.code().defect) {
                Item ref = m.left() != null ? m.left() : m.right();
                RuleResult r = RuleResult.fail(ruleId, severity(m.code()), pair.left.amountField, m.expected(), m.actual(),
                        "[" + pair.name + "] " + describe(m.code(), leftLabel, rightLabel) + (m.reason() == null ? "" : " – " + m.reason()));
                run.record(r);
                ctx.raise(module, r, new RecordRef(ref.collection(), ref.documentId(), ref.transactionRef(), null, null,
                        ref.processor(), ref.paymentMethod(), null), ExecutionContext.evidence(
                        "pair", pair.name, "key", m.key(),
                        leftLabel, m.left() == null ? null : itemEvidence(m.left()),
                        rightLabel, m.right() == null ? null : itemEvidence(m.right())), null);
                run.exceptionsRaised++;
                if (m.left() != null) failedRecords.add(m.left().collection() + "#" + m.left().documentId());
                if (m.right() != null) failedRecords.add(m.right().collection() + "#" + m.right().documentId());
            } else {
                run.record(RuleResult.pass(ruleId));
            }
            ctx.storeResult(MATCH_RESULTS, new Document("pair", pair.name).append("module", module.name())
                    .append("code", m.code().name()).append("defect", m.code().defect).append("key", m.key())
                    .append("transactionRef", m.left() != null ? m.left().transactionRef() : m.right().transactionRef())
                    .append("leftDocumentId", m.left() == null ? null : m.left().documentId())
                    .append("rightDocumentId", m.right() == null ? null : m.right().documentId())
                    .append("leftAmount", m.left() == null ? null : fmt(m.left().amount()))
                    .append("rightAmount", m.right() == null ? null : fmt(m.right().amount()))
                    .append("reason", m.reason()));
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("description", pair.description);
        out.put("left", leftLabel + " (" + lm.collection + ")");
        out.put("right", rightLabel + " (" + rm.collection + ")");
        out.put("leftCount", res.leftCount);
        out.put("rightCount", res.rightCount);
        out.put("leftTotalByCurrency", fmtMap(res.leftTotalByCcy));
        out.put("rightTotalByCurrency", fmtMap(res.rightTotalByCcy));
        out.put("leftDebit", fmt(res.leftDebit));
        out.put("leftCredit", fmt(res.leftCredit));
        out.put("rightDebit", fmt(res.rightDebit));
        out.put("rightCredit", fmt(res.rightCredit));
        Map<String, Long> counts = new LinkedHashMap<>();
        for (Code c : Code.values()) counts.put(c.name(), res.count(c));
        out.put("counts", counts);
        return out;
    }

    private List<Item> load(ExecutionContext ctx, ReconPairConfig pair, ReconSide side, CategoryMapping m, Document filter,
                            ModuleRun run, Set<String> failedRecords, ModuleName module) {
        List<Item> items = new ArrayList<>();
        Long expected = ctx.gateway().count(m.collection, filter);
        long fetched = ctx.gateway().streamById(m.collection, filter, m.idField, doc -> {
            RecordView v = new RecordView(doc, m);
            for (Map.Entry<String, List<String>> f : side.filter.entrySet()) {
                if (!f.getValue().contains(v.str(f.getKey()))) {
                    run.skip("[" + pair.name + "] " + label(side) + " filtered out by " + f.getKey());
                    return;
                }
            }
            run.processed++;
            List<String> parts = new ArrayList<>();
            for (String k : side.keyFields) {
                String val = v.str(k);
                if (val == null) {
                    RuleResult r = RuleResult.fail("RC-KEY-INCOMPLETE", Severity.HIGH, k, "present", "missing",
                            "[" + pair.name + "] " + label(side) + " record lacks matching key " + k);
                    run.record(r);
                    ctx.raise(module, r, RecordRef.of(m, doc), null, null);
                    run.exceptionsRaised++;
                    failedRecords.add(m.collection + "#" + v.documentId());
                    return;
                }
                parts.add(val);
            }
            MoneyValue amt = side.amountField == null ? null : v.money(side.amountField);
            items.add(new Item(String.join("|", parts), amt != null && amt.parseable() ? amt.value() : null,
                    side.currencyField == null ? null : v.str(side.currencyField),
                    side.typeField == null ? null : v.str(side.typeField),
                    side.dateField == null ? null : toDate(v.raw(side.dateField), ctx.zone()),
                    side.drCrField == null ? null : v.str(side.drCrField),
                    m.collection, v.documentId(), v.str("transactionId"), v.str("processorName"), v.str("paymentMethod")));
        });
        run.fetched += fetched;
        if (expected != fetched) {
            run.block("[" + pair.name + "] " + label(side) + ": counted " + expected + " but fetched " + fetched);
        }
        return items;
    }

    static LocalDate toDate(Object raw, ZoneId zone) {
        if (raw instanceof Date d) return d.toInstant().atZone(zone).toLocalDate();
        if (raw instanceof String s && s.length() >= 10) {
            try {
                return LocalDate.parse(s.substring(0, 10), DateTimeFormatter.ISO_LOCAL_DATE);
            } catch (RuntimeException ignored) {
                return null;
            }
        }
        return null;
    }

    private static String label(ReconSide s) {
        return s.label != null ? s.label : s.category;
    }

    private static Severity severity(Code c) {
        return switch (c) {
            case MISSING_IN_RIGHT, MISSING_IN_LEFT, DUPLICATE_LEFT, DUPLICATE_RIGHT, AMOUNT_MISMATCH -> Severity.CRITICAL;
            case CURRENCY_MISMATCH, INVALID_AMOUNT -> Severity.HIGH;
            default -> Severity.MEDIUM;
        };
    }

    private static String describe(Code c, String l, String r) {
        return switch (c) {
            case MISSING_IN_RIGHT -> l + " present, " + r + " missing";
            case MISSING_IN_LEFT -> r + " present, " + l + " missing";
            case DUPLICATE_LEFT -> "Duplicate " + l;
            case DUPLICATE_RIGHT -> "Duplicate " + r;
            case AMOUNT_MISMATCH -> "Amount mismatch " + l + " vs " + r;
            case CURRENCY_MISMATCH -> "Currency mismatch " + l + " vs " + r;
            case INVALID_AMOUNT -> "Invalid amount";
            case LATE -> "Late " + r;
            default -> c.name();
        };
    }

    private static Map<String, Object> itemEvidence(Item i) {
        return ExecutionContext.evidence("collection", i.collection(), "documentId", i.documentId(),
                "transactionRef", i.transactionRef(), "amount", fmt(i.amount()), "currency", i.currency(),
                "type", i.type(), "date", i.date() == null ? null : i.date().toString());
    }

    private static String fmt(BigDecimal b) {
        return b == null ? null : MoneyReader.format(b);
    }

    private static Map<String, String> fmtMap(Map<String, BigDecimal> m) {
        Map<String, String> out = new LinkedHashMap<>();
        m.forEach((k, v) -> out.put(k, fmt(v)));
        return out;
    }
}
