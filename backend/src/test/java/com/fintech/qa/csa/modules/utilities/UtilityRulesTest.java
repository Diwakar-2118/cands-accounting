package com.fintech.qa.csa.modules.utilities;

import com.fintech.qa.csa.config.PlatformConfig.BdfConfig;
import com.fintech.qa.csa.config.PlatformConfig.CategoryMapping;
import com.fintech.qa.csa.config.PlatformConfig.JournalVoucherConfig;
import com.fintech.qa.csa.core.RecordView;
import com.fintech.qa.csa.core.RuleOutcome;
import com.fintech.qa.csa.core.RuleResult;
import org.bson.Document;
import org.junit.jupiter.api.Test;

import java.time.ZoneOffset;
import java.util.Date;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Journal Voucher and UPI Summary BDF rules, with name shapes seen on the C&S Utilities screens (test data). */
class UtilityRulesTest {

    private static JournalVoucherConfig jvCfg() {
        JournalVoucherConfig c = new JournalVoucherConfig();
        c.completedStatuses = List.of("Completed");
        c.notTriggeredJvNames = List.of("JV NOT YET TRIGGERED");
        c.flagNameTokens = Map.of("INTERNATIONAL", "_INTL_", "DOMESTIC", "_DOM_");
        c.schemeNameTokens = Map.of("MC", "_MC_", "VISA", "_VC_");
        return c;
    }

    private static RecordView jv(String name, String scheme, String status, String flag) {
        CategoryMapping m = new CategoryMapping();
        m.fields = Map.of("jvName", "j", "fileName", "f", "scheme", "s", "jvStatus", "st", "fileFlag", "fl");
        return new RecordView(new Document("j", name).append("f", "TN70_X.txt").append("s", scheme).append("st", status)
                .append("fl", flag), m);
    }

    private static RuleOutcome outcome(List<RuleResult> rs, String id) {
        return rs.stream().filter(r -> r.ruleId().equals(id)).findFirst().orElseThrow().outcome();
    }

    @Test
    void completedInternationalMcVoucherPasses() {
        List<RuleResult> rs = UtilityRules.journalVoucher(jv("TC_JV_MC_INTL_190625.csv", "MC", "Completed", "INTERNATIONAL"), jvCfg());
        assertThat(rs).allMatch(r -> r.outcome() == RuleOutcome.PASS);
    }

    @Test
    void internationalVoucherFlaggedDomesticFails() {
        List<RuleResult> rs = UtilityRules.journalVoucher(jv("TC_JV_MC_INTL_280926.csv", "MC", "Completed", "DOMESTIC"), jvCfg());
        assertThat(outcome(rs, "JV-FLAG")).isEqualTo(RuleOutcome.FAIL);
        assertThat(outcome(rs, "JV-SCHEME")).isEqualTo(RuleOutcome.PASS);
    }

    @Test
    void visaVoucherForMcFileFails() {
        assertThat(outcome(UtilityRules.journalVoucher(jv("TC_JV_VC_INTL_161026.csv", "MC", "Completed", "INTERNATIONAL"), jvCfg()),
                "JV-SCHEME")).isEqualTo(RuleOutcome.FAIL);
    }

    @Test
    void notTriggeredVoucherFailsAndSkipsNameChecks() {
        List<RuleResult> rs = UtilityRules.journalVoucher(jv("JV NOT YET TRIGGERED", "MC", "Not Completed", "INTERNATIONAL"), jvCfg());
        assertThat(outcome(rs, "JV-TRIGGERED")).isEqualTo(RuleOutcome.FAIL);
        assertThat(outcome(rs, "JV-STATUS")).isEqualTo(RuleOutcome.FAIL);
        assertThat(outcome(rs, "JV-FLAG")).isEqualTo(RuleOutcome.NOT_APPLICABLE);
    }

    @Test
    void missingConfigurationIsNotConfigured() {
        List<RuleResult> rs = UtilityRules.journalVoucher(jv("TC_JV_MC_INTL_1.csv", "MC", "Completed", "INTERNATIONAL"),
                new JournalVoucherConfig());
        assertThat(outcome(rs, "JV-STATUS")).isEqualTo(RuleOutcome.NOT_CONFIGURED);
        assertThat(outcome(rs, "JV-FLAG")).isEqualTo(RuleOutcome.NOT_CONFIGURED);
    }

    private static BdfConfig bdfCfg() {
        BdfConfig c = new BdfConfig();
        c.fileNameDateRegex = "_(\\d{1,2}-[A-Za-z]+-\\d{4})_";
        c.fileNameDateFormats = List.of("d-MMMM-yyyy", "d-MMM-yyyy");
        return c;
    }

    private static RecordView bdf(String name, String fileDate, Object generated, Date processed) {
        CategoryMapping m = new CategoryMapping();
        m.fields = Map.of("fileName", "n", "fileDate", "d", "bdfGenerated", "g", "processedAt", "p");
        return new RecordView(new Document("n", name).append("d", fileDate).append("g", generated).append("p", processed), m);
    }

    private static Date utc(int y, int mo, int d, int h, int mi) {
        return Date.from(java.time.LocalDateTime.of(y, mo, d, h, mi).toInstant(ZoneOffset.UTC));
    }

    @Test
    void bdfFileDateMatchesNameDate() {
        List<RuleResult> rs = UtilityRules.bdf(bdf("560552-Merchant_Payout_Report_3201_STID_8401_27-October-2026_10.27 1.csv",
                "2026-10-27", true, utc(2026, 10, 27, 11, 55)), bdfCfg(), ZoneOffset.UTC);
        assertThat(rs).allMatch(r -> r.outcome() == RuleOutcome.PASS);
    }

    @Test
    void bdfFileDateDifferentFromNameDateFails() {
        // name says 23 June, file date says 27 October
        List<RuleResult> rs = UtilityRules.bdf(bdf("1596412-Merchant_Payout_Report_3201_STID_8401_23-Jun-2026_11.06_MANDATE 2.csv",
                "2026-10-27", true, utc(2026, 10, 27, 11, 57)), bdfCfg(), ZoneOffset.UTC);
        assertThat(outcome(rs, "BDF-FILE-DATE")).isEqualTo(RuleOutcome.FAIL);
    }

    @Test
    void bdfNotGeneratedAndProcessedBeforeFileDateFail() {
        assertThat(outcome(UtilityRules.bdf(bdf("X_1-December-2026_.csv", "2026-12-01", false, null), bdfCfg(), ZoneOffset.UTC),
                "BDF-GENERATED")).isEqualTo(RuleOutcome.FAIL);
        assertThat(outcome(UtilityRules.bdf(bdf("X_1-December-2026_.csv", "2026-12-01", true, utc(2026, 11, 30, 9, 0)), bdfCfg(),
                ZoneOffset.UTC), "BDF-PROCESSED-ORDER")).isEqualTo(RuleOutcome.FAIL);
    }
}
