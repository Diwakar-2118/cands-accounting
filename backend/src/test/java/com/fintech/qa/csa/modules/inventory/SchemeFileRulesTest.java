package com.fintech.qa.csa.modules.inventory;

import com.fintech.qa.csa.config.PlatformConfig.CategoryMapping;
import com.fintech.qa.csa.config.PlatformConfig.FileNameTimestamp;
import com.fintech.qa.csa.config.PlatformConfig.InventoryConfig;
import com.fintech.qa.csa.core.RecordView;
import com.fintech.qa.csa.core.RuleOutcome;
import com.fintech.qa.csa.core.RuleResult;
import org.bson.Document;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** Scheme Files / Reports screen rules, using the name patterns seen on the C&S screens (values are test data). */
class SchemeFileRulesTest {

    private static RecordView file(String name, String flag, String day, String time) {
        CategoryMapping m = new CategoryMapping();
        m.collection = "files";
        m.fields = Map.of("fileName", "n", "fileFlag", "f", "generationDate", "d", "generationTime", "t");
        return new RecordView(new Document("n", name).append("f", flag).append("d", day).append("t", time), m);
    }

    private static InventoryConfig schemeCfg() {
        InventoryConfig c = new InventoryConfig();
        c.generationTimeFormat = "HH_mm";
        c.fileNameTimestamp = new FileNameTimestamp();
        c.fileNameTimestamp.regex = "^(\\d{7}_\\d{2})CARDINT";
        c.fileNameTimestamp.format = "yyDDDHH_mm";
        c.fileNameTimestamp.toleranceMinutes = 1;
        c.flagNameTokens = Map.of("OUTGOING_MC", "MASTER", "OUTGOING_VISA", "VISA");
        c.companionExtensions = List.of(List.of(".ipm", ".blk"));
        return c;
    }

    private static RuleResult rule(List<RuleResult> rs, String id) {
        return rs.stream().filter(r -> r.ruleId().equals(id)).findFirst().orElseThrow();
    }

    @Test
    void dayOfYearTimestampInSchemeFileName() {
        // 26 = 2026, 337 = 3 December, 16_13 = 16:13
        assertThat(InventoryModule.parseNameTimestamp("2633716_13", "yyDDDHH_mm"))
                .isEqualTo(LocalDateTime.of(2026, 12, 3, 16, 13));
        assertThat(InventoryModule.parseNameTimestamp("03122026_1613", "ddMMyyyy_HHmm"))
                .isEqualTo(LocalDateTime.of(2026, 12, 3, 16, 13));
    }

    @Test
    void nameTimestampWithinToleranceOfFileTime() {
        Set<String> names = Set.of("2633716_12CARDINTVISA_003.txt");
        List<RuleResult> ok = InventoryModule.fileChecks(file("2633716_12CARDINTVISA_003.txt", "OUTGOING_VISA", "2026-12-03", "16_13"),
                schemeCfg(), ZoneOffset.UTC, names);
        assertThat(rule(ok, "INV-NAME-TIMESTAMP").outcome()).isEqualTo(RuleOutcome.PASS);   // 1 minute apart
        List<RuleResult> late = InventoryModule.fileChecks(file("2633716_12CARDINTVISA_003.txt", "OUTGOING_VISA", "2026-12-03", "16_20"),
                schemeCfg(), ZoneOffset.UTC, names);
        assertThat(rule(late, "INV-NAME-TIMESTAMP").outcome()).isEqualTo(RuleOutcome.FAIL);
        List<RuleResult> wrongDay = InventoryModule.fileChecks(file("2633716_13CARDINTMASTER_03.ipm", "OUTGOING_MC", "2026-12-02", "16_13"),
                schemeCfg(), ZoneOffset.UTC, Set.of("2633716_13CARDINTMASTER_03.ipm", "2633716_13CARDINTMASTER_03.blk"));
        assertThat(rule(wrongDay, "INV-NAME-TIMESTAMP").outcome()).isEqualTo(RuleOutcome.FAIL);
    }

    @Test
    void flagMustMatchName() {
        List<RuleResult> rs = InventoryModule.fileChecks(file("2633715_12CARDINTVISA_002.txt", "OUTGOING_MC", "2026-12-03", "15_12"),
                schemeCfg(), ZoneOffset.UTC, Set.of());
        assertThat(rule(rs, "INV-FLAG-NAME").outcome()).isEqualTo(RuleOutcome.FAIL);
        List<RuleResult> ok = InventoryModule.fileChecks(file("2633715_12CARDINTMASTER_02.blk", "OUTGOING_MC", "2026-12-03", "15_12"),
                schemeCfg(), ZoneOffset.UTC, Set.of("2633715_12CARDINTMASTER_02.blk", "2633715_12CARDINTMASTER_02.ipm"));
        assertThat(rule(ok, "INV-FLAG-NAME").outcome()).isEqualTo(RuleOutcome.PASS);
    }

    @Test
    void ipmNeedsItsBlkCompanion() {
        String ipm = "2633709_33CARDINTMASTER_01.ipm";
        assertThat(rule(InventoryModule.fileChecks(file(ipm, "OUTGOING_MC", "2026-12-03", "09_33"), schemeCfg(), ZoneOffset.UTC,
                Set.of(ipm, "2633709_33CARDINTMASTER_01.blk")), "INV-COMPANION").outcome()).isEqualTo(RuleOutcome.PASS);
        RuleResult missing = rule(InventoryModule.fileChecks(file(ipm, "OUTGOING_MC", "2026-12-03", "09_33"), schemeCfg(), ZoneOffset.UTC,
                Set.of(ipm)), "INV-COMPANION");
        assertThat(missing.outcome()).isEqualTo(RuleOutcome.FAIL);
        assertThat(missing.actual()).contains("2633709_33CARDINTMASTER_01.blk");
        // a Visa .txt is not part of a companion group
        assertThat(InventoryModule.fileChecks(file("2633716_12CARDINTVISA_003.txt", "OUTGOING_VISA", "2026-12-03", "16_13"),
                schemeCfg(), ZoneOffset.UTC, Set.of()).stream().noneMatch(r -> r.ruleId().equals("INV-COMPANION"))).isTrue();
    }

    @Test
    void namesWithoutTimestampAreNotApplicable() {
        List<RuleResult> rs = InventoryModule.fileChecks(file("TN70_02122026_IncomingFileGeneration-MC 2.txt", "OUTGOING_MC",
                "2026-12-02", "16_02"), schemeCfg(), ZoneOffset.UTC, Set.of());
        assertThat(rule(rs, "INV-NAME-TIMESTAMP").outcome()).isEqualTo(RuleOutcome.NOT_APPLICABLE);
    }
}
