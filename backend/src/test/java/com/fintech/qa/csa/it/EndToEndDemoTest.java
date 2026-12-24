package com.fintech.qa.csa.it;

import com.fintech.qa.csa.demo.SyntheticDataSeeder;
import com.fintech.qa.csa.exception.ExceptionRecord;
import com.fintech.qa.csa.execution.Execution;
import com.fintech.qa.csa.execution.ExecutionService;
import com.fintech.qa.csa.execution.ExecutionStatus;
import com.fintech.qa.csa.execution.ModuleName;
import com.fintech.qa.csa.execution.ModuleRun;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoDatabase;
import org.bson.Document;
import org.bson.types.Decimal128;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Runs every module against the synthetic demo database (embedded MongoDB) and verifies the exceptions raised against
 * the defects the seeder injected, rule by rule. Also verifies completeness, independent totals, read-only behaviour and
 * role-based access.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("demo")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class EndToEndDemoTest {

    @Autowired ExecutionService executions;
    @Autowired SyntheticDataSeeder seeder;
    @Autowired MongoTemplate app;
    @Autowired MongoClient client;
    @Autowired MockMvc mvc;
    @Autowired com.fintech.qa.csa.dashboard.TransactionViewService transactionView;

    Execution execution;
    Map<String, Long> sourceCountsBefore;

    @BeforeAll
    void runAll() {
        sourceCountsBefore = sourceCounts();
        execution = executions.runSync(seeder.businessDate(), List.of(), "TEST", "it");
    }

    private Map<String, Long> sourceCounts() {
        MongoDatabase db = client.getDatabase(SyntheticDataSeeder.DB);
        Map<String, Long> m = new TreeMap<>();
        for (String c : db.listCollectionNames()) m.put(c, db.getCollection(c).countDocuments());
        return m;
    }

    private Map<String, Integer> actual(ModuleName module) {
        Map<String, Integer> out = new TreeMap<>();
        app.find(new Query(Criteria.where("executionId").is(execution.id).and("module").is(module)), ExceptionRecord.class)
                .forEach(e -> out.merge(e.ruleId, 1, Integer::sum));
        return out;
    }

    @Test
    void everyInjectedDefectIsDetectedAndNothingElse() {
        for (ModuleName m : ModuleName.values()) {
            Map<String, Integer> expected = new TreeMap<>(seeder.manifest().getOrDefault(m.name(), Map.of()));
            assertThat(actual(m)).as("exceptions by rule for %s", m).isEqualTo(expected);
        }
    }

    @Test
    void completenessHoldsForEveryModule() {
        for (ModuleRun r : execution.modules) {
            assertThat(r.fetched).as("%s fetched = processed + skipped", r.module).isEqualTo(r.processed + r.skipped);
            r.skipReasons.forEach((reason, n) -> assertThat(reason).isNotBlank());
        }
        ModuleRun txn = execution.module(ModuleName.TRANSACTION);
        assertThat(txn.expectedCount).isEqualTo(txn.fetched).isEqualTo(403L); // 400 originals + 3 duplicates
    }

    @Test
    void statusesNeverOverstateSuccess() {
        assertThat(execution.module(ModuleName.TRANSACTION).status).isEqualTo(ExecutionStatus.COMPLETED_WITH_FAILURES);
        assertThat(execution.module(ModuleName.ACCOUNTING).status).isEqualTo(ExecutionStatus.COMPLETED_WITH_FAILURES);
        assertThat(execution.module(ModuleName.RECONCILIATION).status).isEqualTo(ExecutionStatus.COMPLETED_WITH_FAILURES);
        assertThat(execution.module(ModuleName.AUTH_CLEARING).status).isEqualTo(ExecutionStatus.COMPLETED_WITH_FAILURES);
        assertThat(execution.module(ModuleName.REPORTS).status).isEqualTo(ExecutionStatus.COMPLETED_WITH_FAILURES);
        // No Mastercard / Visa specs supplied and no settlement fee/tax rules → cannot be complete
        assertThat(execution.module(ModuleName.SCHEME_SPEC).status).isEqualTo(ExecutionStatus.INCOMPLETE);
        assertThat(execution.module(ModuleName.SETTLEMENT).status).isEqualTo(ExecutionStatus.INCOMPLETE);
        for (ModuleName m : List.of(ModuleName.OUTGOING_FILES, ModuleName.OUTGOING_FILE_DATA, ModuleName.JOURNAL_VOUCHER, ModuleName.UPI_BDF)) {
            assertThat(execution.module(m).status).as(m.name() + " " + execution.module(m).blockingIssues).isEqualTo(ExecutionStatus.COMPLETED_WITH_FAILURES);
        }
        assertThat(execution.status).isEqualTo(ExecutionStatus.INCOMPLETE);
    }

    @Test
    @SuppressWarnings("unchecked")
    void totalsMatchAnIndependentRecalculation() {
        MongoDatabase db = client.getDatabase(SyntheticDataSeeder.DB);
        Date from = Date.from(seeder.businessDate().atStartOfDay().toInstant(ZoneOffset.UTC));
        Date to = Date.from(seeder.businessDate().plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC));
        Map<String, BigDecimal> expected = new TreeMap<>();
        for (Document d : db.getCollection("syn_cs_transactions").find(new Document("txnDate", new Document("$gte", from).append("$lt", to)))) {
            Object g = d.get("amounts", Document.class).get("gross");
            BigDecimal v = g instanceof Decimal128 x ? x.bigDecimalValue() : new BigDecimal(g.toString());
            expected.merge(d.getString("currency"), v, BigDecimal::add);
        }
        Map<String, String> reported = (Map<String, String>) execution.module(ModuleName.TRANSACTION).metrics.get("totalAmountByCurrency");
        assertThat(reported.keySet()).isEqualTo(expected.keySet());
        expected.forEach((ccy, v) -> assertThat(new BigDecimal(reported.get(ccy))).isEqualByComparingTo(v));
        assertThat(execution.module(ModuleName.TRANSACTION).rules.get("TXN-TOTALS").counts)
                .doesNotContainKeys(com.fintech.qa.csa.core.RuleOutcome.FAIL, com.fintech.qa.csa.core.RuleOutcome.ERROR);
    }

    @Test
    void sourceDataIsNeverModified() {
        assertThat(sourceCounts()).isEqualTo(sourceCountsBefore);
    }

    @Test
    void exceptionsCarryTraceableEvidenceAndMaskedCardData() {
        List<ExceptionRecord> all = app.find(new Query(Criteria.where("executionId").is(execution.id)), ExceptionRecord.class);
        assertThat(all).isNotEmpty().allSatisfy(e -> {
            assertThat(e.ruleId).isNotBlank();
            assertThat(e.collection).isNotBlank();
            assertThat(e.severity).isNotNull();
            assertThat(e.failureReason).isNotBlank();
        });
        all.stream().filter(e -> e.module == ModuleName.TRANSACTION && e.evidence != null && e.evidence.get("cardNumber") != null)
                .forEach(e -> assertThat(e.evidence.get("cardNumber").toString()).contains("*"));
    }

    @Test
    void lifecycleDrillDownShowsEveryStage() throws Exception {
        ExceptionRecord acc = app.findOne(new Query(Criteria.where("executionId").is(execution.id)
                .and("ruleId").is("ACC-MISSING")), ExceptionRecord.class);
        mvc.perform(get("/api/transactions/" + acc.transactionId + "/lifecycle").with(httpBasic("viewer", "viewer-demo")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stages.length()").value(7))
                .andExpect(jsonPath("$.stages[0].status").value("PASS"))
                .andExpect(jsonPath("$.stages[5].stage").value("ACCOUNTING"))
                .andExpect(jsonPath("$.stages[5].status").value("FAIL"))
                .andExpect(jsonPath("$.endToEndComplete").value(false));
    }

    @Test
    void roleBasedAccess() throws Exception {
        mvc.perform(get("/api/dashboard/overview")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/dashboard/overview").with(httpBasic("viewer", "viewer-demo"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.kpis.totalTransactions.value").value(403));
        mvc.perform(post("/api/executions").with(httpBasic("viewer", "viewer-demo")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"businessDate\":\"" + seeder.businessDate() + "\",\"modules\":[\"REPORTS\"]}")).andExpect(status().isForbidden());
        mvc.perform(get("/api/discovery").with(httpBasic("analyst", "analyst-demo"))).andExpect(status().isForbidden());
        mvc.perform(get("/api/exceptions/export?format=csv&executionId=" + execution.id).with(httpBasic("viewer", "viewer-demo")))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/exceptions/export?format=xlsx&executionId=" + execution.id).with(httpBasic("analyst", "analyst-demo")))
                .andExpect(status().isOk());
        mvc.perform(get("/api/discovery?sampleSize=20").with(httpBasic("admin", "admin-demo"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.collections.length()").value(15));
    }

    @Test
    @SuppressWarnings("unchecked")
    void generalLedgerIsBuiltAndImbalanceDetected() {
        Map<String, Object> totals = (Map<String, Object>) execution.module(ModuleName.ACCOUNTING).metrics.get("generalLedgerTotals");
        assertThat(totals.get("balanced")).isEqualTo(false);
        assertThat(new BigDecimal(totals.get("difference").toString())).isEqualByComparingTo("-5"); // credit 5.00 too high
        List<Map<String, Object>> rows = (List<Map<String, Object>>) execution.module(ModuleName.ACCOUNTING).metrics.get("generalLedger");
        assertThat(rows).extracting(r -> r.get("ledger")).contains("SYN Merchant Acquiring", "SYN Merchant Payable", "SYN Suspense Ledger");
    }

    @Test
    void qaAssistBugReportEdgeCasesAndScenarios() throws Exception {
        ExceptionRecord e = app.findOne(new Query(Criteria.where("executionId").is(execution.id).and("ruleId").is("TXN-006")),
                ExceptionRecord.class);
        mvc.perform(get("/api/qa-assist/bug-report/" + e.id).with(httpBasic("viewer", "viewer-demo")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.priority").value("High"))
                .andExpect(jsonPath("$.stepsToReproduce.length()").value(4))
                .andExpect(jsonPath("$.markdown").isNotEmpty());
        mvc.perform(get("/api/qa-assist/status").with(httpBasic("viewer", "viewer-demo")))
                .andExpect(jsonPath("$.ai").value(org.hamcrest.Matchers.startsWith("DISABLED")));
        mvc.perform(get("/api/qa-assist/edge-cases?executionId=" + execution.id).with(httpBasic("viewer", "viewer-demo")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.findings[?(@.type=='DEPENDENCY')]").isNotEmpty())
                .andExpect(jsonPath("$.findings[?(@.type=='STANDARD_EDGE_CASE')]").isNotEmpty());
        mvc.perform(post("/api/qa-assist/scenarios").with(httpBasic("viewer", "viewer-demo")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"module\":\"ACCOUNTING\"}")).andExpect(status().isForbidden());
        mvc.perform(post("/api/qa-assist/scenarios").with(httpBasic("analyst", "analyst-demo")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"module\":\"ACCOUNTING\",\"requirement\":\"Refunds must reverse the original ledger posting\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.baselineScenarios[0].ruleId").value("ACC-MISSING"))
                .andExpect(jsonPath("$.ai.ok").value(false)); // AI disabled → no external call, explicit error
    }

    @Test
    void missingSourceOrMappingIsIncompleteNotSuccess() {
        Map<String, Object> issues = new LinkedHashMap<>();
        for (ModuleRun r : execution.modules) {
            if (r.status == ExecutionStatus.SUCCESS) {
                assertThat(r.blockingIssues).isEmpty();
            }
            issues.put(r.module.name(), r.blockingIssues);
        }
        assertThat((List<?>) issues.get("SCHEME_SPEC")).anyMatch(s -> s.toString().contains("DEP-03"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void schemeAndProcessorViewAddsUpAndFlagsTransactionsMissingFromAccounting() {
        Map<String, Object> o = transactionView.overview(execution.id, null);
        Map<String, Object> totals = (Map<String, Object>) o.get("totals");
        long total = ((Number) totals.get("count")).longValue();
        assertThat(total).isEqualTo(execution.module(ModuleName.TRANSACTION).processed);
        long byClass = List.of("success", "failed", "pending", "unclassified").stream()
                .mapToLong(k -> ((Number) totals.get(k)).longValue()).sum();
        assertThat(byClass).isEqualTo(total);
        for (String dim : List.of("schemes", "processors")) {
            List<Map<String, Object>> groups = (List<Map<String, Object>>) o.get(dim);
            assertThat(groups.stream().mapToLong(g -> ((Number) g.get("count")).longValue()).sum()).as(dim).isEqualTo(total);
        }
        List<Map<String, Object>> schemes = (List<Map<String, Object>>) o.get("schemes");
        assertThat(schemes).extracting(g -> g.get("name")).containsSubsequence(
                "Cross-border", "Mastercard", "Visa", "RuPay", "UPI", "BNPL", "Wallets", "Netbanking");
        assertThat(schemes.stream().filter(g -> g.get("name").equals("RuPay")).mapToLong(g -> ((Number) g.get("count")).longValue()).sum()).isPositive();
        assertThat(o.get("accountingValidated")).isEqualTo(true);
        assertThat(((Number) totals.get("notInAccounting")).longValue())
                .isEqualTo(((Number) execution.module(ModuleName.ACCOUNTING).metrics.get("accountingPending")).longValue())
                .isPositive();

        Map<String, Object> proc = ((List<Map<String, Object>>) o.get("processors")).get(0);
        Map<String, Object> page = transactionView.list(execution.id, null, (String) proc.get("name"), "FAILED", null, null, 0, 2000);
        assertThat(((Number) page.get("total")).longValue()).isEqualTo(((Number) proc.get("failed")).longValue());
        assertThat((List<Map<String, Object>>) page.get("rows")).allSatisfy(r -> {
            assertThat(r.get("statusClass")).isEqualTo("FAILED");
            assertThat(r).doesNotContainKey("cardNumber");
        });
        List<Map<String, Object>> procs = (List<Map<String, Object>>) o.get("processors");
        assertThat(procs).extracting(g -> g.get("name")).contains("ICICI").doesNotContain("AcmePay");
        assertThat(procs).allSatisfy(g -> assertThat(g.get("wrongProcessor")).isEqualTo(g.get("name").equals("UNLISTED_PROC")));
        long byCurrency = 0;
        for (String ccy : (java.util.Set<String>) o.get("currencies")) {
            byCurrency += ((Number) ((Map<String, Object>) transactionView.overview(execution.id, ccy).get("totals")).get("count")).longValue();
        }
        assertThat(byCurrency).isEqualTo(total);
        Map<String, Object> missing = transactionView.list(execution.id, null, null, null, "NOT_IN_ACCOUNTING", null, 0, 2000);
        assertThat(((Number) missing.get("total")).longValue()).isEqualTo(((Number) totals.get("notInAccounting")).longValue());
    }

    @Test
    void configurationPageIsAdminOnlyNeverReturnsSecretsAndValidatesTheMapping() throws Exception {
        mvc.perform(get("/api/configuration/source").with(httpBasic("analyst", "analyst-demo"))).andExpect(status().isForbidden());
        mvc.perform(get("/api/configuration/source").with(httpBasic("admin", "admin-demo"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.password").doesNotExist())
                .andExpect(jsonPath("$.passwordSet").exists());
        mvc.perform(post("/api/configuration/source/test").with(httpBasic("admin", "admin-demo")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"uri\":\"not-a-mongo-uri\",\"database\":\"x\",\"password\":\"s3cret\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.ok").value(false))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("s3cret"))));
        mvc.perform(post("/api/configuration/mapping/validate").with(httpBasic("admin", "admin-demo")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"yaml\":\"{categories: {CS_TRANSACTIONS: {collecton: typo}}}\"}"))
                .andExpect(jsonPath("$.valid").value(false));
        mvc.perform(get("/api/configuration/mapping/template").with(httpBasic("admin", "admin-demo")))
                .andExpect(status().isOk()).andExpect(content().string(org.hamcrest.Matchers.containsString("transactionView")));
        // The demo mapping comes from a file, so the page must refuse to overwrite it.
        mvc.perform(put("/api/configuration/mapping").with(httpBasic("admin", "admin-demo")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"yaml\":\"label: x\"}")).andExpect(status().isConflict());
    }

    @Test
    void environmentsAreListedForEveryoneEditableByAdminsAndNeverEchoSecrets() throws Exception {
        mvc.perform(put("/api/configuration/environments/qa").with(httpBasic("analyst", "analyst-demo"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"QA\"}")).andExpect(status().isForbidden());
        mvc.perform(put("/api/configuration/environments/qa").with(httpBasic("admin", "admin-demo")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"QA\",\"uri\":\"mongodb://127.0.0.1:1/qa_db\",\"liveSync\":true,\"liveSyncMinutes\":5,"
                                + "\"urls\":[{\"label\":\"Portal\",\"url\":\"https://qa.example.test\"}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("QA"))
                .andExpect(jsonPath("$.liveSyncMinutes").value(5))
                .andExpect(jsonPath("$.password").doesNotExist());
        mvc.perform(get("/api/environments").with(httpBasic("analyst", "analyst-demo"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.environments[?(@.code=='QA')].urls[0].url").value("https://qa.example.test"))
                .andExpect(jsonPath("$.environments[0].uri").doesNotExist());
        // Not a web address -> 400; bad connection string -> ok=false without echoing the secret.
        mvc.perform(put("/api/configuration/environments/QA").with(httpBasic("admin", "admin-demo")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"urls\":[{\"label\":\"x\",\"url\":\"javascript:alert(1)\"}]}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/configuration/environments/QA/test").with(httpBasic("admin", "admin-demo")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"uri\":\"not-a-mongo-uri\",\"password\":\"s3cret\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.ok").value(false))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("s3cret"))));
        mvc.perform(post("/api/environments/QA/activate").with(httpBasic("viewer", "viewer-demo"))).andExpect(status().isForbidden());
        mvc.perform(delete("/api/configuration/environments/QA").with(httpBasic("admin", "admin-demo"))).andExpect(status().isOk());
        // C&S API counts: nothing is called while no environment with API settings is active.
        mvc.perform(get("/api/cands-api/summary?from=2026-11-18&to=2026-11-18").with(httpBasic("viewer", "viewer-demo")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.state").value("NOT_CONFIGURED"));
        mvc.perform(get("/api/cands-api/transactions?from=2026-11-18&to=2026-11-18&platform=PAYU").with(httpBasic("viewer", "viewer-demo")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.state").value("NOT_CONFIGURED"))
                .andExpect(jsonPath("$.total").value(0));
    }
}
