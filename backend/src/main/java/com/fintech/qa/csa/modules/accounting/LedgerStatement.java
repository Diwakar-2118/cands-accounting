package com.fintech.qa.csa.modules.accounting;

import com.fintech.qa.csa.core.MoneyValue;
import com.fintech.qa.csa.core.RecordView;
import com.fintech.qa.csa.core.RuleResult;
import com.fintech.qa.csa.core.Severity;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Per-ledger daily statement recomputed from the accounting entries actually read, in the shape of the Accounting
 * Entry screen: opening balance, one row per description (event) with debit / credit counts and amounts, running
 * balance (DR positive) and closing balance. With stored ledger balances it checks the roll-forward
 * (opening + debits - credits = closing) and opening-balance continuity (today's opening = yesterday's closing).
 */
public class LedgerStatement {

    /** Stored balance of one ledger for one day; amounts signed, DR positive. */
    public record Balance(BigDecimal opening, BigDecimal closing) {
    }

    private static final class Line {
        long drCount, crCount;
        BigDecimal dr = BigDecimal.ZERO, cr = BigDecimal.ZERO;
    }

    private final String descriptionField;
    private final Map<String, Map<String, Line>> ledgers = new TreeMap<>();

    public LedgerStatement(String descriptionField) {
        this.descriptionField = descriptionField == null ? "description" : descriptionField;
    }

    public void post(RecordView e) {
        String desc = e.str(descriptionField);
        if (desc == null) desc = e.str("ttCode") == null ? "(no description)" : "TT " + e.str("ttCode");
        String drLedger = e.str("debitLedger");
        String crLedger = e.str("creditLedger");
        if (drLedger != null) {
            Line l = ledgers.computeIfAbsent(drLedger, k -> new LinkedHashMap<>()).computeIfAbsent(desc, k -> new Line());
            l.drCount++;
            l.dr = l.dr.add(amount(e.money("debitAmount")));
        }
        if (crLedger != null) {
            Line l = ledgers.computeIfAbsent(crLedger, k -> new LinkedHashMap<>()).computeIfAbsent(desc, k -> new Line());
            l.crCount++;
            l.cr = l.cr.add(amount(e.money("creditAmount")));
        }
    }

    private static BigDecimal amount(MoneyValue v) {
        return v != null && v.parseable() ? v.value() : BigDecimal.ZERO;
    }

    public java.util.Set<String> ledgerNames() {
        return ledgers.keySet();
    }

    public BigDecimal movement(String ledger) {
        BigDecimal m = BigDecimal.ZERO;
        for (Line l : ledgers.getOrDefault(ledger, Map.of()).values()) m = m.add(l.dr).subtract(l.cr);
        return m;
    }

    /** Statement rows for one ledger; opening may be null when no stored balance exists. */
    public Map<String, Object> statement(String ledger, Balance today) {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("ledger", ledger);
        BigDecimal running = today == null ? null : today.opening();
        s.put("openingBalance", signed(running));
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map.Entry<String, Line> e : ledgers.getOrDefault(ledger, Map.of()).entrySet()) {
            Line l = e.getValue();
            if (running != null) running = running.add(l.dr).subtract(l.cr);
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("description", e.getKey());
            r.put("debitCount", l.drCount);
            r.put("debitAmount", money(l.dr));
            r.put("creditCount", l.crCount);
            r.put("creditAmount", money(l.cr));
            r.put("balance", signed(running));
            rows.add(r);
        }
        s.put("rows", rows);
        s.put("computedClosing", signed(running));
        s.put("storedClosing", today == null ? null : signed(today.closing()));
        return s;
    }

    /** opening + debits - credits must equal the stored closing balance. */
    public RuleResult rollForward(String ledger, Balance today) {
        if (today == null || today.opening() == null || today.closing() == null) {
            return RuleResult.fail("ACC-LEDGER-ROLLFORWARD", Severity.HIGH, "closingBalance", "stored opening and closing balance",
                    "missing", "Ledger " + ledger + " has postings but no stored balance for the day");
        }
        BigDecimal expected = today.opening().add(movement(ledger));
        return expected.compareTo(today.closing()) == 0 ? RuleResult.pass("ACC-LEDGER-ROLLFORWARD")
                : RuleResult.fail("ACC-LEDGER-ROLLFORWARD", Severity.CRITICAL, "closingBalance", signed(expected),
                signed(today.closing()), "Ledger " + ledger + ": opening + debits - credits does not equal the closing balance");
    }

    /** Today's opening must equal the previous day's closing. */
    public static RuleResult continuity(String ledger, Balance today, Balance previous) {
        if (today == null || today.opening() == null) return RuleResult.notApplicable("ACC-LEDGER-OPENING", "no stored balance today");
        if (previous == null || previous.closing() == null) {
            return RuleResult.notApplicable("ACC-LEDGER-OPENING", "no stored balance for the previous day");
        }
        return today.opening().compareTo(previous.closing()) == 0 ? RuleResult.pass("ACC-LEDGER-OPENING")
                : RuleResult.fail("ACC-LEDGER-OPENING", Severity.CRITICAL, "openingBalance", signed(previous.closing())
                        + " (previous closing)", signed(today.opening()),
                "Ledger " + ledger + ": opening balance does not carry forward the previous day's closing balance");
    }

    /** Two decimals at least (statement style), never fewer digits than stored. */
    static String money(BigDecimal v) {
        BigDecimal x = v.stripTrailingZeros();
        return x.setScale(Math.max(2, x.scale())).toPlainString();
    }

    /** Formats a signed balance the way the screen shows it: absolute amount + DR / CR. */
    public static String signed(BigDecimal v) {
        if (v == null) return null;
        return money(v.abs()) + (v.signum() < 0 ? " CR" : " DR");
    }

    /** Reads a stored balance: signed amount, or amount + side field (DR / CR). */
    public static BigDecimal readBalance(RecordView r, String amountField, String sideField) {
        MoneyValue v = r.money(amountField);
        if (v == null || !v.parseable()) return null;
        String side = r.str(sideField);
        return side != null && side.trim().equalsIgnoreCase("CR") ? v.value().abs().negate() : v.value();
    }
}
