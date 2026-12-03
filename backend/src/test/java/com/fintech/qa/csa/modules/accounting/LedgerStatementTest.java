package com.fintech.qa.csa.modules.accounting;

import com.fintech.qa.csa.config.PlatformConfig.CategoryMapping;
import com.fintech.qa.csa.core.RecordView;
import com.fintech.qa.csa.core.RuleOutcome;
import org.bson.Document;
import org.bson.types.Decimal128;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Ledger statement roll-forward, using the figures shown on the Accounting Entry screen (test data). */
class LedgerStatementTest {

    private static final String LEDGER = "Sundry Suspense Merchant Acquiring";
    private static final CategoryMapping M = new CategoryMapping();

    static {
        M.fields = Map.of("debitLedger", "dr", "creditLedger", "cr", "debitAmount", "da", "creditAmount", "ca", "description", "desc");
    }

    private static RecordView credit(String desc, String amount) {
        return new RecordView(new Document("dr", "Other").append("cr", LEDGER).append("da", new Decimal128(new BigDecimal(amount)))
                .append("ca", new Decimal128(new BigDecimal(amount))).append("desc", desc), M);
    }

    private static RecordView debit(String desc, String amount) {
        return new RecordView(new Document("dr", LEDGER).append("cr", "Other").append("da", new Decimal128(new BigDecimal(amount)))
                .append("ca", new Decimal128(new BigDecimal(amount))).append("desc", desc), M);
    }

    private static LedgerStatement screenDay() {
        LedgerStatement s = new LedgerStatement("description");
        s.post(credit("Void", "3327.00"));
        s.post(credit("Void", "3327.00"));                                      // 2 credits = 6,654.00
        for (int i = 0; i < 92; i++) s.post(credit("Purchase/Sale Transactions - Outgoing", "1000.00"));
        s.post(credit("Purchase/Sale Transactions - Outgoing", "36107.39"));   // 93 credits = 128,107.39
        for (int i = 0; i < 17; i++) s.post(debit("Approved Transaction", "3000.00"));
        s.post(debit("Approved Transaction", "15519.10"));                     // 18 debits = 66,519.10
        return s;
    }

    @Test
    void statementRowsAndRunningBalanceMatchTheScreen() {
        LedgerStatement s = screenDay();
        LedgerStatement.Balance b = new LedgerStatement.Balance(new BigDecimal("105312373.82"), new BigDecimal("105244131.53"));
        Map<String, Object> st = s.statement(LEDGER, b);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) st.get("rows");
        assertThat(st.get("openingBalance")).isEqualTo("105312373.82 DR");
        assertThat(rows.get(0)).containsEntry("description", "Void").containsEntry("creditCount", 2L)
                .containsEntry("creditAmount", "6654.00").containsEntry("balance", "105305719.82 DR");
        assertThat(rows.get(1)).containsEntry("creditCount", 93L).containsEntry("creditAmount", "128107.39")
                .containsEntry("balance", "105177612.43 DR");
        assertThat(rows.get(2)).containsEntry("debitCount", 18L).containsEntry("debitAmount", "66519.10")
                .containsEntry("balance", "105244131.53 DR");
        assertThat(s.rollForward(LEDGER, b).outcome()).isEqualTo(RuleOutcome.PASS);
    }

    @Test
    void wrongClosingOrBrokenCarryForwardFails() {
        LedgerStatement s = screenDay();
        LedgerStatement.Balance wrong = new LedgerStatement.Balance(new BigDecimal("105312373.82"), new BigDecimal("105244141.53"));
        assertThat(s.rollForward(LEDGER, wrong).outcome()).isEqualTo(RuleOutcome.FAIL);
        assertThat(s.rollForward(LEDGER, null).outcome()).isEqualTo(RuleOutcome.FAIL);
        LedgerStatement.Balance today = new LedgerStatement.Balance(new BigDecimal("105312373.82"), null);
        assertThat(LedgerStatement.continuity(LEDGER, today,
                new LedgerStatement.Balance(null, new BigDecimal("105312373.82"))).outcome()).isEqualTo(RuleOutcome.PASS);
        assertThat(LedgerStatement.continuity(LEDGER, today,
                new LedgerStatement.Balance(null, new BigDecimal("105312000.00"))).outcome()).isEqualTo(RuleOutcome.FAIL);
    }

    @Test
    void creditBalancesAreShownAsCr() {
        assertThat(LedgerStatement.signed(new BigDecimal("-10.50"))).isEqualTo("10.50 CR");
    }
}
