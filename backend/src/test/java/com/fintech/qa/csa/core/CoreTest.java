package com.fintech.qa.csa.core;

import com.fintech.qa.csa.exception.ExceptionService;
import com.fintech.qa.csa.execution.ExecutionStatus;
import com.fintech.qa.csa.execution.ModuleName;
import com.fintech.qa.csa.execution.ModuleRun;
import com.fintech.qa.csa.source.ReadOnlyMongoGateway;
import org.bson.Document;
import org.bson.types.Decimal128;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CoreTest {

    @Test
    void moneyReaderIsExactAndFlagsFloatingPoint() {
        assertThat(MoneyReader.read(new Decimal128(new BigDecimal("10.10")), 0).value()).isEqualByComparingTo("10.10");
        assertThat(MoneyReader.read("  250.005 ", 0).value()).isEqualByComparingTo("250.005");
        assertThat(MoneyReader.read(12345L, 2).value()).isEqualByComparingTo("123.45");
        assertThat(MoneyReader.read(7, 0).value()).isEqualByComparingTo("7");
        MoneyValue d = MoneyReader.read(0.1d, 0);
        assertThat(d.floating()).isTrue();
        assertThat(d.value()).isEqualByComparingTo("0.1");
        assertThat(MoneyReader.read("abc", 0).parseable()).isFalse();
        assertThat(MoneyReader.read("", 0).parseable()).isFalse();
        assertThat(MoneyReader.read(Double.NaN, 0).parseable()).isFalse();
        assertThat(MoneyReader.read(null, 0)).isNull();
        // No floating point drift when summing
        BigDecimal sum = BigDecimal.ZERO;
        for (int i = 0; i < 10; i++) sum = sum.add(MoneyReader.read("0.1", 0).value());
        assertThat(sum).isEqualByComparingTo("1.0");
    }

    @Test
    void fieldPathsHandleNestedDocumentsAndArrays() {
        Document d = Document.parse("{a: {b: {c: 'x'}}, legs: [{amt: 1}, {amt: 2}]}");
        assertThat(FieldPaths.get(d, "a.b.c")).isEqualTo("x");
        assertThat(FieldPaths.get(d, "legs.1.amt")).isEqualTo(2);
        assertThat(FieldPaths.get(d, "legs.5.amt")).isNull();
        assertThat(FieldPaths.get(d, "a.missing.c")).isNull();
        assertThat(FieldPaths.get(d, "legs.x")).isNull();
    }

    @Test
    void maskingRemovesSensitiveDataAndMasksPan() {
        assertThat(Masking.maskPan("card 4111111111111111 used")).isEqualTo("card 411111******1111 used");
        assertThat(Masking.maskPan("rrn 123456789012")).isEqualTo("rrn 123456789012"); // 12 digits is not PAN-like
        Document d = Document.parse("{pan: '5500000000000004', cvv: '123', nested: {PIN_Block: 'x', ok: 1}, list: [{cvv2: '1'}]}");
        Document s = Masking.sanitize(d);
        assertThat(s.getString("pan")).isEqualTo("550000******0004");
        assertThat(s).doesNotContainKey("cvv");
        assertThat(s.get("nested", Document.class)).doesNotContainKey("PIN_Block").containsKey("ok");
        assertThat(((List<?>) s.get("list")).get(0)).isEqualTo(new Document());
    }

    @Test
    void completenessEquationAndStatusRules() {
        ModuleRun ok = new ModuleRun(ModuleName.TRANSACTION);
        ok.fetched = 3;
        ok.expectedCount = 3L;
        ok.recordOutcome(List.of(RuleResult.pass("R1")));
        ok.recordOutcome(List.of(RuleResult.pass("R1")));
        ok.skip("out of scope");
        assertThat(ok.finish().status).isEqualTo(ExecutionStatus.SUCCESS);

        ModuleRun fail = new ModuleRun(ModuleName.TRANSACTION);
        fail.fetched = 1;
        fail.recordOutcome(List.of(RuleResult.fail("R1", Severity.HIGH, null, "a", "b", "x")));
        assertThat(fail.finish().status).isEqualTo(ExecutionStatus.COMPLETED_WITH_FAILURES);

        ModuleRun gap = new ModuleRun(ModuleName.TRANSACTION);
        gap.fetched = 1;
        gap.recordOutcome(List.of(RuleResult.notConfigured("R1", "x")));
        assertThat(gap.finish().status).as("missing configuration is never success").isEqualTo(ExecutionStatus.INCOMPLETE);

        ModuleRun lost = new ModuleRun(ModuleName.TRANSACTION);
        lost.fetched = 2;
        lost.recordOutcome(List.of(RuleResult.pass("R1")));
        assertThat(lost.finish().status).isEqualTo(ExecutionStatus.INCOMPLETE);
        assertThat(lost.blockingIssues).anyMatch(s -> s.contains("Completeness equation"));

        ModuleRun drift = new ModuleRun(ModuleName.TRANSACTION);
        drift.fetched = 1;
        drift.expectedCount = 2L;
        drift.recordOutcome(List.of(RuleResult.pass("R1")));
        assertThat(drift.finish().status).isEqualTo(ExecutionStatus.INCOMPLETE);

        assertThatThrownBy(() -> new ModuleRun(ModuleName.TRANSACTION).skip(" ")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void gatewayRejectsWriteStagesAnywhereInPipeline() {
        assertThatThrownBy(() -> ReadOnlyMongoGateway.assertReadOnly(List.of(new Document("$out", "x"))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ReadOnlyMongoGateway.assertReadOnly(List.of(new Document("$facet",
                new Document("a", List.of(new Document("$merge", new Document("into", "y"))))))))
                .isInstanceOf(IllegalArgumentException.class);
        ReadOnlyMongoGateway.assertReadOnly(List.of(new Document("$match", new Document("a", 1)),
                new Document("$group", new Document("_id", null))));
    }

    @Test
    void csvExportNeutralisesFormulaInjectionAndQuotes() throws Exception {
        Method m = ExceptionService.class.getDeclaredMethod("csvCell", Object.class);
        m.setAccessible(true);
        assertThat(m.invoke(null, "=SUM(A1)")).isEqualTo("'=SUM(A1)");
        assertThat(m.invoke(null, "a,b")).isEqualTo("\"a,b\"");
        assertThat(m.invoke(null, "say \"hi\"")).isEqualTo("\"say \"\"hi\"\"\"");
        assertThat(m.invoke(null, (Object) null)).isEqualTo("");
    }
}
