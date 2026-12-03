package com.fintech.qa.csa.modules.accounting;

import com.fintech.qa.csa.config.PlatformConfig.AccountingConfig;
import com.fintech.qa.csa.config.PlatformConfig.TtCodeRule;
import com.fintech.qa.csa.core.MoneyReader;
import com.fintech.qa.csa.core.MoneyValue;
import com.fintech.qa.csa.core.RecordView;
import com.fintech.qa.csa.core.RuleResult;
import com.fintech.qa.csa.core.Severity;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Pure accounting comparison: for one transaction, the expected entries derived from the TT code master versus the
 * actual accounting entries found for it.
 */
public class AccountingEngine {

    public record Outcome(List<RuleResult> results, List<Map<String, Object>> expected, List<Map<String, Object>> actual,
                          boolean eligible) {
    }

    private final List<TtCodeRule> master;
    private final AccountingConfig cfg;

    public AccountingEngine(List<TtCodeRule> master, AccountingConfig cfg) {
        this.master = master == null ? List.of() : master;
        this.cfg = cfg;
    }

    public boolean isConfigured() {
        return !master.isEmpty();
    }

    public boolean eligible(RecordView txn) {
        return cfg.eligibleTransactionStatuses.contains(txn.str("transactionStatus"));
    }

    public List<TtCodeRule> expectedRules(RecordView txn) {
        String type = txn.str("transactionType");
        String processor = txn.str("processorName");
        String method = txn.str("paymentMethod");
        return master.stream()
                .filter(r -> Objects.equals(r.transactionType, type))
                .filter(r -> r.processor == null || r.processor.equals(processor))
                .filter(r -> r.paymentMethod == null || r.paymentMethod.equals(method))
                .toList();
    }

    public Outcome evaluate(RecordView txn, List<RecordView> entries) {
        List<RuleResult> out = new ArrayList<>();
        List<Map<String, Object>> expectedView = new ArrayList<>();
        List<Map<String, Object>> actualView = entries.stream().map(AccountingEngine::entryView).toList();

        if (cfg.eligibleTransactionStatuses.isEmpty()) {
            out.add(RuleResult.notConfigured("ACC-ELIGIBILITY", "accounting.eligibleTransactionStatuses (DEP-05)"));
            return new Outcome(out, expectedView, actualView, false);
        }
        boolean eligible = eligible(txn);
        if (!eligible) {
            if (entries.isEmpty()) {
                out.add(RuleResult.notApplicable("ACC-INELIGIBLE", "transaction not eligible and not accounted"));
            } else {
                out.add(RuleResult.fail("ACC-INELIGIBLE", Severity.HIGH, "transactionStatus",
                        "no accounting for status " + txn.str("transactionStatus"), entries.size() + " entries",
                        "Accounting entry generated for an ineligible transaction"));
            }
            return new Outcome(out, expectedView, actualView, false);
        }

        List<TtCodeRule> rules = expectedRules(txn);
        if (rules.isEmpty()) {
            out.add(RuleResult.notConfigured("ACC-TTCODE", "TT code mapping for transactionType=" + txn.str("transactionType")
                    + " processor=" + txn.str("processorName")));
            return new Outcome(out, expectedView, actualView, true);
        }

        int expectedEntries = 0;
        for (TtCodeRule rule : rules) {
            BigDecimal expectedAmount = basis(rule, txn);
            expectedEntries += rule.entriesPerTransaction;
            Map<String, Object> ev = new LinkedHashMap<>();
            ev.put("ttCode", rule.ttCode);
            ev.put("debitLedger", rule.debitLedger);
            ev.put("creditLedger", rule.creditLedger);
            ev.put("amount", expectedAmount == null ? null : MoneyReader.format(expectedAmount));
            ev.put("source", rule.source);
            expectedView.add(ev);

            List<RecordView> forCode = entries.stream().filter(e -> rule.ttCode.equals(e.str("ttCode"))).toList();
            if (forCode.isEmpty()) {
                out.add(RuleResult.fail("ACC-MISSING", Severity.CRITICAL, "ttCode", rule.ttCode, "no entry",
                        "Missing accounting entry for TT code " + rule.ttCode));
                continue;
            }
            out.add(forCode.size() > rule.entriesPerTransaction
                    ? RuleResult.fail("ACC-DUPLICATE", Severity.CRITICAL, "ttCode", rule.entriesPerTransaction + " entr(y/ies)",
                    forCode.size() + " entries", "Duplicate accounting entries for TT code " + rule.ttCode)
                    : RuleResult.pass("ACC-DUPLICATE"));
            RecordView e = forCode.get(0);
            out.add(eq("ACC-DEBIT-LEDGER", "debitLedger", rule.debitLedger, e.str("debitLedger"), Severity.HIGH));
            out.add(eq("ACC-CREDIT-LEDGER", "creditLedger", rule.creditLedger, e.str("creditLedger"), Severity.HIGH));
            out.add(amount("ACC-DEBIT-AMOUNT", "debitAmount", expectedAmount, e.money("debitAmount")));
            out.add(amount("ACC-CREDIT-AMOUNT", "creditAmount", expectedAmount, e.money("creditAmount")));
            if (cfg.successAccountingStatuses.isEmpty()) {
                out.add(RuleResult.notConfigured("ACC-STATUS", "accounting.successAccountingStatuses"));
            } else {
                String st = e.str("accountingStatus");
                out.add(st != null && cfg.successAccountingStatuses.contains(st) ? RuleResult.pass("ACC-STATUS")
                        : RuleResult.fail("ACC-STATUS", Severity.HIGH, "accountingStatus", "one of " + cfg.successAccountingStatuses,
                        String.valueOf(st), "Accounting status is not successful"));
            }
        }
        for (RecordView e : entries) {
            String code = e.str("ttCode");
            if (rules.stream().noneMatch(r -> r.ttCode.equals(code))) {
                out.add(RuleResult.fail("ACC-TTCODE", Severity.HIGH, "ttCode",
                        "one of " + rules.stream().map(r -> r.ttCode).toList(), String.valueOf(code),
                        "Incorrect TT code for transaction type " + txn.str("transactionType")));
            }
        }
        out.add(entries.size() == expectedEntries ? RuleResult.pass("ACC-COUNT")
                : RuleResult.fail("ACC-COUNT", Severity.MEDIUM, null, String.valueOf(expectedEntries), String.valueOf(entries.size()),
                "Accounting entry count differs from expected"));
        return new Outcome(out, expectedView, actualView, true);
    }

    static BigDecimal basis(TtCodeRule rule, RecordView txn) {
        String field = rule.amountBasis == null || rule.amountBasis.isBlank() ? "transactionAmount"
                : rule.amountBasis.startsWith("field:") ? rule.amountBasis.substring(6) : rule.amountBasis;
        MoneyValue v = txn.money(field);
        return v != null && v.parseable() ? v.value() : null;
    }

    private static RuleResult eq(String id, String field, String expected, String actual, Severity sev) {
        return Objects.equals(expected, actual) ? RuleResult.pass(id)
                : RuleResult.fail(id, sev, field, expected, String.valueOf(actual), "Incorrect " + field);
    }

    private static RuleResult amount(String id, String field, BigDecimal expected, MoneyValue actual) {
        if (expected == null) {
            return RuleResult.error(id, field, "Expected amount cannot be derived from the transaction");
        }
        if (actual == null || !actual.parseable()) {
            return RuleResult.fail(id, Severity.CRITICAL, field, MoneyReader.format(expected), "missing/invalid", "Accounting amount missing");
        }
        return expected.compareTo(actual.value()) == 0 ? RuleResult.pass(id)
                : RuleResult.fail(id, Severity.CRITICAL, field, MoneyReader.format(expected), MoneyReader.format(actual.value()),
                "Incorrect " + field);
    }

    static Map<String, Object> entryView(RecordView e) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("documentId", e.documentId());
        m.put("ttCode", e.str("ttCode"));
        m.put("debitLedger", e.str("debitLedger"));
        m.put("creditLedger", e.str("creditLedger"));
        MoneyValue d = e.money("debitAmount");
        MoneyValue c = e.money("creditAmount");
        m.put("debitAmount", d == null || !d.parseable() ? null : MoneyReader.format(d.value()));
        m.put("creditAmount", c == null || !c.parseable() ? null : MoneyReader.format(c.value()));
        m.put("accountingStatus", e.str("accountingStatus"));
        m.put("accountingReference", e.str("accountingReference"));
        return m;
    }
}
