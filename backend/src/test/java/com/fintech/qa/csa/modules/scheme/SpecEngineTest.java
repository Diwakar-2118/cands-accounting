package com.fintech.qa.csa.modules.scheme;

import com.fintech.qa.csa.config.PlatformConfig.CategoryMapping;
import com.fintech.qa.csa.core.RecordView;
import com.fintech.qa.csa.core.RuleOutcome;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Uses placeholder rules (TEST-ONLY) – they are not Mastercard or Visa specification content.
 */
class SpecEngineTest {

    private static SpecRule rule(SpecRule.Check check) {
        SpecRule r = new SpecRule();
        r.id = "TEST-1";
        r.scheme = "TESTSCHEME";
        r.field = "f";
        r.check = check;
        r.source = new SpecRule.Source();
        r.source.document = "test-doc";
        r.source.section = "1.1";
        r.source.page = "1";
        return r;
    }

    private static RecordView rec(Object value, String mt) {
        CategoryMapping m = new CategoryMapping();
        m.fields.putAll(Map.of("f", "f", "messageType", "mt", "cond", "c"));
        return new RecordView(new Document("f", value).append("mt", mt).append("c", "Y"), m);
    }

    @Test
    void checks() {
        SpecEngine e = new SpecEngine();
        assertThat(e.apply(rule(SpecRule.Check.PRESENCE), rec(null, "X")).outcome()).isEqualTo(RuleOutcome.FAIL);
        SpecRule fixed = rule(SpecRule.Check.LENGTH_FIXED);
        fixed.length = 3;
        assertThat(e.apply(fixed, rec("abc", "X")).outcome()).isEqualTo(RuleOutcome.PASS);
        assertThat(e.apply(fixed, rec("abcd", "X")).outcome()).isEqualTo(RuleOutcome.FAIL);
        SpecRule values = rule(SpecRule.Check.VALID_VALUES);
        values.values = List.of("01", "02");
        assertThat(e.apply(values, rec("03", "X")).outcome()).isEqualTo(RuleOutcome.FAIL);
        values.messageTypes = List.of("Y");
        assertThat(e.apply(values, rec("03", "X")).outcome()).isEqualTo(RuleOutcome.NOT_APPLICABLE);
        assertThat(e.apply(rule(SpecRule.Check.NUMERIC), rec("12a", "X")).outcome()).isEqualTo(RuleOutcome.FAIL);
        assertThat(e.apply(rule(SpecRule.Check.CURRENCY_ISO), rec("356", "X")).outcome()).isEqualTo(RuleOutcome.PASS);
        assertThat(e.apply(rule(SpecRule.Check.CURRENCY_ISO), rec("ZZZ", "X")).outcome()).isEqualTo(RuleOutcome.FAIL);
        SpecRule cond = rule(SpecRule.Check.CONDITIONAL_PRESENCE);
        cond.conditionField = "cond";
        cond.conditionValues = List.of("Y");
        assertThat(e.apply(cond, rec(null, "X")).outcome()).isEqualTo(RuleOutcome.FAIL);
        SpecRule unclear = rule(SpecRule.Check.PRESENCE);
        unclear.status = SpecRule.Status.NEEDS_CLARIFICATION;
        assertThat(e.apply(unclear, rec(null, "X")).outcome()).isEqualTo(RuleOutcome.NEEDS_CLARIFICATION);
    }

    @Test
    void rulesWithoutSourceReferenceAreDowngradedToNeedsClarification(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("test.json"), """
                {"scheme":"TESTSCHEME","document":"test-doc","rules":[
                  {"id":"OK","field":"f","check":"PRESENCE","source":{"section":"2","page":"5"}},
                  {"id":"NOSRC","field":"f","check":"PRESENCE"},
                  {"id":"NOLEN","field":"f","check":"LENGTH_FIXED","source":{"section":"2","page":"5"}}]}
                """);
        SpecCatalog c = SpecCatalog.load(dir.toString());
        assertThat(c.rules()).hasSize(3);
        assertThat(c.rules().get(0).status).isEqualTo(SpecRule.Status.CONFIRMED);
        assertThat(c.rules().get(0).source.document).isEqualTo("test-doc");
        assertThat(c.rules().get(1).status).isEqualTo(SpecRule.Status.NEEDS_CLARIFICATION);
        assertThat(c.rules().get(2).status).isEqualTo(SpecRule.Status.NEEDS_CLARIFICATION);
        assertThat(c.issues()).hasSize(2);
        assertThat(SpecCatalog.load(dir.resolve("missing").toString()).issues()).hasSize(1);
        assertThat(SpecCatalog.load(null).rules()).isEmpty();
    }
}
