package com.fintech.qa.csa.modules.accounting;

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
import java.util.TreeMap;

/**
 * Independent general-ledger view built from the accounting entries actually read (paired debit/credit model):
 * debit, credit and balance per ledger, plus the double-entry balance check. Read-only; nothing is posted.
 */
public class GeneralLedger {

    private static final String MISSING = "(no ledger)";

    private final Map<String, BigDecimal[]> byLedger = new TreeMap<>();
    private BigDecimal totalDebit = BigDecimal.ZERO;
    private BigDecimal totalCredit = BigDecimal.ZERO;
    private long entries;
    private final List<Map<String, Object>> unbalanced = new ArrayList<>();

    public void post(RecordView e) {
        entries++;
        BigDecimal dr = amount(e.money("debitAmount"));
        BigDecimal cr = amount(e.money("creditAmount"));
        String drLedger = e.str("debitLedger") == null ? MISSING : e.str("debitLedger");
        String crLedger = e.str("creditLedger") == null ? MISSING : e.str("creditLedger");
        byLedger.computeIfAbsent(drLedger, k -> new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO})[0] =
                byLedger.get(drLedger)[0].add(dr);
        byLedger.computeIfAbsent(crLedger, k -> new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO})[1] =
                byLedger.get(crLedger)[1].add(cr);
        totalDebit = totalDebit.add(dr);
        totalCredit = totalCredit.add(cr);
        if (dr.compareTo(cr) != 0 && unbalanced.size() < 50) {
            Map<String, Object> u = new LinkedHashMap<>();
            u.put("documentId", e.documentId());
            u.put("transactionId", e.str("transactionId"));
            u.put("ttCode", e.str("ttCode"));
            u.put("debit", MoneyReader.format(dr));
            u.put("credit", MoneyReader.format(cr));
            unbalanced.add(u);
        }
    }

    private static BigDecimal amount(MoneyValue v) {
        return v != null && v.parseable() ? v.value() : BigDecimal.ZERO;
    }

    public List<Map<String, Object>> rows() {
        List<Map<String, Object>> out = new ArrayList<>();
        byLedger.forEach((ledger, a) -> {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("ledger", ledger);
            r.put("debit", MoneyReader.format(a[0]));
            r.put("credit", MoneyReader.format(a[1]));
            r.put("balance", MoneyReader.format(a[0].subtract(a[1])));
            out.add(r);
        });
        return out;
    }

    public Map<String, Object> totals() {
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("entries", entries);
        t.put("totalDebit", MoneyReader.format(totalDebit));
        t.put("totalCredit", MoneyReader.format(totalCredit));
        t.put("difference", MoneyReader.format(totalDebit.subtract(totalCredit)));
        t.put("balanced", totalDebit.compareTo(totalCredit) == 0);
        return t;
    }

    public List<Map<String, Object>> unbalancedEntries() {
        return unbalanced;
    }

    public RuleResult balanceCheck() {
        if (entries == 0) {
            return RuleResult.notApplicable("ACC-BALANCE", "no accounting entries");
        }
        return totalDebit.compareTo(totalCredit) == 0 ? RuleResult.pass("ACC-BALANCE")
                : RuleResult.fail("ACC-BALANCE", Severity.CRITICAL, "debitAmount/creditAmount",
                "total debit = total credit", MoneyReader.format(totalDebit) + " vs " + MoneyReader.format(totalCredit),
                "General ledger does not balance: difference " + MoneyReader.format(totalDebit.subtract(totalCredit))
                        + " across " + unbalanced.size() + " unbalanced entr(y/ies)");
    }
}
