package com.fintech.qa.csa.modules.accounting;

import com.fintech.qa.csa.config.PlatformConfig.AccountingConfig;
import com.fintech.qa.csa.config.PlatformConfig.CategoryMapping;
import com.fintech.qa.csa.config.PlatformConfig.TtCodeRule;
import com.fintech.qa.csa.core.RecordView;
import com.fintech.qa.csa.core.RuleOutcome;
import com.fintech.qa.csa.core.RuleResult;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class AccountingEngineTest {

    private CategoryMapping txnMap;
    private CategoryMapping accMap;
    private AccountingEngine engine;
    private AccountingConfig cfg;

    @BeforeEach
    void setUp() {
        txnMap = new CategoryMapping();
        txnMap.fields.putAll(Map.of("transactionId", "id", "transactionStatus", "st", "transactionType", "type",
                "transactionAmount", "amt", "netAmount", "net", "processorName", "proc"));
        accMap = new CategoryMapping();
        accMap.fields.putAll(Map.of("transactionId", "ref", "ttCode", "tt", "debitLedger", "dr", "creditLedger", "cr",
                "debitAmount", "dra", "creditAmount", "cra", "accountingStatus", "st"));
        TtCodeRule completion = new TtCodeRule();
        completion.ttCode = "PU001";
        completion.transactionType = "Completion";
        completion.debitLedger = "Merchant Acquiring_PU";
        completion.creditLedger = "Merchant Payable_PU";
        TtCodeRule voidRule = new TtCodeRule();
        voidRule.ttCode = "PU002";
        voidRule.transactionType = "Void";
        voidRule.processor = "PayU";
        voidRule.debitLedger = "Merchant Payable_PU";
        voidRule.creditLedger = "Merchant Acquiring_PU";
        voidRule.amountBasis = "netAmount";
        cfg = new AccountingConfig();
        cfg.eligibleTransactionStatuses.add("SUCCESS");
        cfg.successAccountingStatuses.add("POSTED");
        engine = new AccountingEngine(List.of(completion, voidRule), cfg);
    }

    private RecordView txn(String type, String status) {
        return new RecordView(new Document("id", "T1").append("st", status).append("type", type).append("amt", "100.00")
                .append("net", "97.50").append("proc", "PayU"), txnMap);
    }

    private RecordView entry(String tt, String dr, String cr, String amt, String status) {
        return new RecordView(new Document("ref", "T1").append("tt", tt).append("dr", dr).append("cr", cr)
                .append("dra", amt).append("cra", amt).append("st", status), accMap);
    }

    private static List<String> defects(AccountingEngine.Outcome o) {
        return o.results().stream().filter(r -> r.outcome().isDefect()).map(RuleResult::ruleId).toList();
    }

    @Test
    void correctEntryPasses() {
        AccountingEngine.Outcome o = engine.evaluate(txn("Completion", "SUCCESS"),
                List.of(entry("PU001", "Merchant Acquiring_PU", "Merchant Payable_PU", "100", "POSTED")));
        assertThat(defects(o)).isEmpty();
        assertThat(o.expected()).hasSize(1);
        assertThat(o.actual()).hasSize(1);
    }

    @Test
    void detectsMissingDuplicateLedgerAmountStatusAndTtCode() {
        assertThat(defects(engine.evaluate(txn("Completion", "SUCCESS"), List.of()))).containsExactlyInAnyOrder("ACC-MISSING", "ACC-COUNT");
        RecordView ok = entry("PU001", "Merchant Acquiring_PU", "Merchant Payable_PU", "100", "POSTED");
        assertThat(defects(engine.evaluate(txn("Completion", "SUCCESS"), List.of(ok, ok))))
                .containsExactlyInAnyOrder("ACC-DUPLICATE", "ACC-COUNT");
        assertThat(defects(engine.evaluate(txn("Completion", "SUCCESS"),
                List.of(entry("PU001", "Wrong", "Merchant Payable_PU", "100", "POSTED"))))).containsExactly("ACC-DEBIT-LEDGER");
        assertThat(defects(engine.evaluate(txn("Completion", "SUCCESS"),
                List.of(entry("PU001", "Merchant Acquiring_PU", "Wrong", "100", "POSTED"))))).containsExactly("ACC-CREDIT-LEDGER");
        assertThat(defects(engine.evaluate(txn("Completion", "SUCCESS"),
                List.of(entry("PU001", "Merchant Acquiring_PU", "Merchant Payable_PU", "99.99", "POSTED")))))
                .containsExactlyInAnyOrder("ACC-DEBIT-AMOUNT", "ACC-CREDIT-AMOUNT");
        assertThat(defects(engine.evaluate(txn("Completion", "SUCCESS"),
                List.of(entry("PU001", "Merchant Acquiring_PU", "Merchant Payable_PU", "100", "FAILED"))))).containsExactly("ACC-STATUS");
        assertThat(defects(engine.evaluate(txn("Completion", "SUCCESS"),
                List.of(entry("PU002", "Merchant Payable_PU", "Merchant Acquiring_PU", "100", "POSTED")))))
                .containsExactlyInAnyOrder("ACC-MISSING", "ACC-TTCODE");
    }

    @Test
    void reversalUsesItsOwnMappingAndAmountBasis() {
        RecordView v = txn("Void", "SUCCESS");
        assertThat(defects(engine.evaluate(v, List.of(entry("PU002", "Merchant Payable_PU", "Merchant Acquiring_PU", "97.50", "POSTED"))))).isEmpty();
        assertThat(defects(engine.evaluate(v, List.of(entry("PU002", "Merchant Payable_PU", "Merchant Acquiring_PU", "100", "POSTED")))))
                .contains("ACC-DEBIT-AMOUNT");
    }

    @Test
    void ineligibleTransactionsMustNotBeAccounted() {
        assertThat(defects(engine.evaluate(txn("Completion", "FAILED"),
                List.of(entry("PU001", "Merchant Acquiring_PU", "Merchant Payable_PU", "100", "POSTED"))))).containsExactly("ACC-INELIGIBLE");
        assertThat(engine.evaluate(txn("Completion", "FAILED"), List.of()).results().get(0).outcome()).isEqualTo(RuleOutcome.NOT_APPLICABLE);
    }

    @Test
    void unmappedTypeOrEmptyMasterIsNotConfigured() {
        assertThat(engine.evaluate(txn("Refund", "SUCCESS"), List.of()).results().get(0).outcome()).isEqualTo(RuleOutcome.NOT_CONFIGURED);
        AccountingEngine empty = new AccountingEngine(List.of(), new AccountingConfig());
        assertThat(empty.isConfigured()).isFalse();
        assertThat(empty.evaluate(txn("Completion", "SUCCESS"), List.of()).results().get(0).outcome()).isEqualTo(RuleOutcome.NOT_CONFIGURED);
    }
}
