package com.fintech.qa.csa.modules.inventory;

import com.fintech.qa.csa.config.PlatformConfig;
import com.fintech.qa.csa.config.PlatformConfig.CategoryMapping;
import com.fintech.qa.csa.config.PlatformConfig.ExpectedItem;
import com.fintech.qa.csa.config.PlatformConfig.InventoryConfig;
import com.fintech.qa.csa.config.PlatformConfigLoader;
import com.fintech.qa.csa.core.RecordView;
import com.fintech.qa.csa.core.RuleOutcome;
import com.fintech.qa.csa.core.RuleResult;
import com.fintech.qa.csa.execution.ExecutionContext;
import com.fintech.qa.csa.execution.ExecutionStatus;
import com.fintech.qa.csa.execution.ModuleName;
import com.fintech.qa.csa.execution.ModuleRun;
import com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException;
import org.bson.Document;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InventoryRulesTest {

    private static final LocalDate BD = LocalDate.of(2026, 12, 2); // a Wednesday

    @Test
    void fileNamePatternResolvesBusinessDateTokens() {
        String p = InventoryModule.resolvePattern("SET_{yyyyMMdd}_\\d+\\.csv", BD, BD);
        assertThat("SET_20261202_1.csv").matches(p);
        assertThat("SET_20261203_1.csv").doesNotMatch(p);
    }

    @Test
    void scheduleByDayOfWeek() {
        ExpectedItem i = new ExpectedItem();
        i.days = List.of("MONDAY");
        assertThat(InventoryModule.scheduled(i, BD)).isFalse();
        i.days = List.of("WEDNESDAY");
        assertThat(InventoryModule.scheduled(i, BD)).isTrue();
    }

    @Test
    void actualChecksDelayStatusEmptyCountAndRejected() {
        CategoryMapping m = new CategoryMapping();
        m.fields.putAll(Map.of("fileName", "n", "generationTime", "t", "fileStatus", "s", "fileFlag", "f",
                "recordCount", "r", "trailerRecordCount", "tr", "rejectedCount", "rej", "fileSize", "size"));
        ExpectedItem item = new ExpectedItem();
        item.id = "X";
        item.name = "X";
        item.cutoffTime = "09:00";
        item.generatedOnDayOffset = 1;
        InventoryConfig cfg = new InventoryConfig();
        cfg.processedStatuses.add("PROCESSED");
        cfg.failedStatuses.add("FAILED");
        cfg.validFlags.add("A");
        Date late = Date.from(BD.plusDays(1).atTime(9, 30).toInstant(ZoneOffset.UTC));
        RecordView bad = new RecordView(new Document("n", "x").append("t", late).append("s", "FAILED").append("f", "Z")
                .append("r", 0L).append("tr", 5L).append("rej", 2).append("size", 10L), m);
        List<RuleResult> r = new InventoryModule().checkActual(item, bad, cfg, BD, ZoneId.of("UTC"), ModuleName.REPORTS);
        assertThat(r).filteredOn(x -> x.outcome() == RuleOutcome.FAIL).extracting(RuleResult::ruleId)
                .containsExactlyInAnyOrder("INV-DELAYED", "INV-STATUS", "INV-FLAG", "INV-EMPTY", "INV-COUNT", "INV-REJECTED");
        Date onTime = Date.from(BD.plusDays(1).atTime(8, 59).toInstant(ZoneOffset.UTC));
        RecordView good = new RecordView(new Document("n", "x").append("t", onTime).append("s", "PROCESSED").append("f", "A")
                .append("r", 5L).append("tr", 5L).append("rej", 0).append("size", 10L), m);
        assertThat(new InventoryModule().checkActual(item, good, cfg, BD, ZoneId.of("UTC"), ModuleName.REPORTS))
                .noneMatch(x -> x.outcome().isDefect());
    }

    @Test
    void unconfiguredInventoryMeansCompletenessCannotBeConfirmed() {
        ExecutionContext ctx = new ExecutionContext("E1", BD, new PlatformConfig(), null, e -> { });
        ModuleRun run = new InventoryModule().run(ModuleName.REPORTS, ctx);
        assertThat(run.status).isEqualTo(ExecutionStatus.INCOMPLETE);
        assertThat(run.blockingIssues.get(0)).contains("completeness cannot be confirmed");
    }

    @Test
    void configLoaderRejectsUnknownKeysAndParsesDemoConfig() throws Exception {
        InputStream bad = new ByteArrayInputStream("categories: {}\ntypoKey: 1\n".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> PlatformConfigLoader.parse(bad)).isInstanceOf(UnrecognizedPropertyException.class);
        try (InputStream in = getClass().getResourceAsStream("/config/demo-platform-config.yml")) {
            PlatformConfig c = PlatformConfigLoader.parse(in);
            assertThat(c.categories).containsKey("CS_TRANSACTIONS");
            assertThat(c.categories.get("VISA_CLEARING").fields).containsEntry("rrn", "rrn");
            assertThat(c.reconciliationPairs).hasSize(5);
            assertThat(c.journalVoucher.category).isEqualTo("JOURNAL_VOUCHERS");
            assertThat(c.outgoingFileInventory.companionExtensions).containsExactly(List.of(".ipm", ".blk"));
        }
    }

    @Test
    void realEnvironmentTemplateParsesAndPlaceholdersAreNotMapped() throws Exception {
        java.nio.file.Path t = java.nio.file.Path.of("..", "config-templates", "cands-platform-config.template.yml");
        try (InputStream in = java.nio.file.Files.newInputStream(t)) {
            PlatformConfig c = PlatformConfigLoader.parse(in);
            assertThat(c.categories.get("JOURNAL_VOUCHERS").isConfigured()).isFalse();
            assertThat(c.categories.get("JOURNAL_VOUCHERS").path("jvName")).isNull();
            assertThat(c.outgoingFileInventory.fileNameTimestamp.format).isEqualTo("yyDDDHH_mm");
            assertThat(c.ttCodeMaster).isEmpty();
        }
    }
}
