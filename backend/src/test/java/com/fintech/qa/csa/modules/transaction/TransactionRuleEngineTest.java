package com.fintech.qa.csa.modules.transaction;

import com.fintech.qa.csa.config.PlatformConfig;
import com.fintech.qa.csa.config.PlatformConfig.CategoryMapping;
import com.fintech.qa.csa.config.PlatformConfig.ReferenceRule;
import com.fintech.qa.csa.config.PlatformConfig.TransactionRules;
import com.fintech.qa.csa.core.RecordView;
import com.fintech.qa.csa.core.RuleOutcome;
import com.fintech.qa.csa.core.RuleResult;
import org.bson.Document;
import org.bson.types.Decimal128;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TransactionRuleEngineTest {

    private CategoryMapping mapping;
    private TransactionRules rules;

    @BeforeEach
    void setUp() {
        mapping = new CategoryMapping();
        mapping.collection = "t";
        mapping.fields.putAll(Map.ofEntries(Map.entry("transactionId", "id"), Map.entry("category", "cat"),
                Map.entry("mid", "m.mid"), Map.entry("merchantName", "m.name"), Map.entry("transactionAmount", "amt"),
                Map.entry("netAmount", "net"), Map.entry("mdr", "mdr"), Map.entry("currency", "ccy"), Map.entry("rrn", "rrn"),
                Map.entry("arn", "arn"), Map.entry("transactionStatus", "st"), Map.entry("settlementStatus", "sst"),
                Map.entry("paymentReleaseStatus", "rel"), Map.entry("processorName", "proc"), Map.entry("transactionType", "type"),
                Map.entry("schemeStatus", "sch")));
        rules = new TransactionRules();
        ReferenceRule rrn = new ReferenceRule();
        rrn.required = true;
        rrn.pattern = "\\d{12}";
        rules.rrnRules.put("Cards", rrn);
        rules.rrnRules.put("*", new ReferenceRule());
        rules.arnRules.put("*", new ReferenceRule());
        rules.midPattern = "M\\d{3}";
        rules.netAmountDeductionFields = List.of("mdr");
        rules.processors.addAll(List.of("PayU", "Airtel"));
        rules.validValues.put("transactionType", List.of("COMPLETION"));
        rules.validValues.put("transactionStatus", List.of("SUCCESS", "FAILED"));
        rules.validValues.put("schemeStatus", List.of("OK"));
        rules.validValues.put("settlementStatus", List.of("SETTLED", "UNSETTLED"));
        rules.validValues.put("paymentReleaseStatus", List.of("RELEASED", "HELD"));
        rules.statusClassification.success.add("SUCCESS");
        rules.statusClassification.failed.add("FAILED");
        rules.holdRules.holdCategories.add("Hold");
        rules.holdRules.forbiddenSettlementStatuses.add("SETTLED");
    }

    private Document valid() {
        return new Document("id", "T1").append("cat", "Cards").append("m", new Document("mid", "M001").append("name", "Shop"))
                .append("amt", new Decimal128(new BigDecimal("100.00"))).append("net", new Decimal128(new BigDecimal("98.20")))
                .append("mdr", new Decimal128(new BigDecimal("1.80"))).append("ccy", "INR").append("rrn", "123456789012")
                .append("st", "SUCCESS").append("sst", "SETTLED").append("rel", "RELEASED").append("proc", "PayU")
                .append("type", "COMPLETION").append("sch", "OK");
    }

    private List<RuleResult> eval(Document d) {
        return new TransactionRuleEngine(rules).evaluate(new RecordView(d, mapping));
    }

    private static RuleOutcome outcome(List<RuleResult> r, String id) {
        return r.stream().filter(x -> x.ruleId().equals(id)).findFirst().orElseThrow().outcome();
    }

    @Test
    void validTransactionPassesEveryRule() {
        List<RuleResult> r = eval(valid());
        assertThat(r).noneMatch(x -> x.outcome().isDefect());
        assertThat(outcome(r, "TXN-017")).isEqualTo(RuleOutcome.NOT_APPLICABLE);
    }

    @Test
    void missingTransactionIdFails() {
        assertThat(outcome(eval(valid().append("id", " ")), "TXN-001")).isEqualTo(RuleOutcome.FAIL);
    }

    @Test
    void rrnRequiredByCategoryAndFormatChecked() {
        assertThat(outcome(eval(valid().append("rrn", null)), "TXN-002")).isEqualTo(RuleOutcome.FAIL);
        assertThat(outcome(eval(valid().append("rrn", "12AB")), "TXN-002")).isEqualTo(RuleOutcome.FAIL);
        assertThat(outcome(eval(valid().append("cat", "UPI").append("rrn", null)), "TXN-002")).isEqualTo(RuleOutcome.NOT_APPLICABLE);
    }

    @Test
    void amountBoundaries() {
        assertThat(outcome(eval(valid().append("amt", new Decimal128(BigDecimal.ZERO))), "TXN-005")).isEqualTo(RuleOutcome.FAIL);
        assertThat(outcome(eval(valid().append("amt", "-1")), "TXN-005")).isEqualTo(RuleOutcome.FAIL);
        assertThat(outcome(eval(valid().append("amt", "100.001")), "TXN-005")).as("INR has 2 decimals").isEqualTo(RuleOutcome.FAIL);
        assertThat(outcome(eval(valid().append("amt", "abc")), "TXN-005")).isEqualTo(RuleOutcome.FAIL);
        assertThat(outcome(eval(valid().append("ccy", "XXX1")), "TXN-005")).isEqualTo(RuleOutcome.FAIL);
        assertThat(outcome(eval(valid().append("amt", 100.0d)), "TXN-TYPE-AMOUNT")).isEqualTo(RuleOutcome.FAIL);
        rules.zeroAmountAllowedCategories.add("Cards");
        assertThat(outcome(eval(valid().append("amt", "0").append("net", "-1.80")), "TXN-005")).isEqualTo(RuleOutcome.PASS);
    }

    @Test
    void netAmountIsRecomputedExactly() {
        assertThat(outcome(eval(valid().append("net", "98.21")), "TXN-006")).isEqualTo(RuleOutcome.FAIL);
        assertThat(outcome(eval(valid().append("net", "98.2000")), "TXN-006")).isEqualTo(RuleOutcome.PASS);
        assertThat(outcome(eval(valid().append("mdr", null)), "TXN-006")).isEqualTo(RuleOutcome.FAIL);
        rules.treatMissingDeductionAsZero = true;
        assertThat(outcome(eval(valid().append("mdr", null).append("net", "100")), "TXN-006")).isEqualTo(RuleOutcome.PASS);
    }

    @Test
    void statusesProcessorAndMid() {
        List<RuleResult> r = eval(valid().append("sst", "SETLED").append("proc", "Acme").append("m",
                new Document("mid", "X1").append("name", "Shop")));
        assertThat(outcome(r, "TXN-011")).isEqualTo(RuleOutcome.FAIL);
        assertThat(outcome(r, "TXN-007")).isEqualTo(RuleOutcome.FAIL);
        assertThat(outcome(r, "TXN-003F")).isEqualTo(RuleOutcome.FAIL);
        assertThat(outcome(eval(valid().append("st", "WEIRD")), "TXN-016")).isEqualTo(RuleOutcome.FAIL);
    }

    @Test
    void holdTransactionMustNotBeSettled() {
        assertThat(outcome(eval(valid().append("cat", "Hold")), "TXN-017")).isEqualTo(RuleOutcome.FAIL);
        assertThat(outcome(eval(valid().append("cat", "Hold").append("sst", "UNSETTLED")), "TXN-017")).isEqualTo(RuleOutcome.PASS);
    }

    @Test
    void missingConfigurationIsReportedAsNotConfiguredNeverPass() {
        List<RuleResult> r = new TransactionRuleEngine(new PlatformConfig.TransactionRules()).evaluate(new RecordView(valid(), mapping));
        for (String id : List.of("TXN-002", "TXN-003F", "TXN-006", "TXN-007", "TXN-008", "TXN-009", "TXN-010", "TXN-011", "TXN-012",
                "TXN-013", "TXN-016", "TXN-017")) {
            assertThat(outcome(r, id)).as(id).isEqualTo(RuleOutcome.NOT_CONFIGURED);
        }
        CategoryMapping empty = new CategoryMapping();
        empty.collection = "t";
        assertThat(outcome(new TransactionRuleEngine(rules).evaluate(new RecordView(valid(), empty)), "TXN-001"))
                .isEqualTo(RuleOutcome.NOT_CONFIGURED);
    }

    @Test
    void validValuesCanBeOverriddenPerCategory() {
        rules.validValuesByCategory.put("UPI", Map.of("transactionType", List.of("COLLECT")));
        assertThat(outcome(eval(valid().append("cat", "UPI").append("type", "COLLECT")), "TXN-008")).isEqualTo(RuleOutcome.PASS);
        assertThat(outcome(eval(valid().append("cat", "UPI")), "TXN-008")).isEqualTo(RuleOutcome.FAIL);
    }
}
