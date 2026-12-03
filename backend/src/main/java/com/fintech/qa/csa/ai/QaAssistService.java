package com.fintech.qa.csa.ai;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fintech.qa.csa.config.PlatformConfig;
import com.fintech.qa.csa.config.PlatformConfigLoader;
import com.fintech.qa.csa.core.RuleOutcome;
import com.fintech.qa.csa.core.Severity;
import com.fintech.qa.csa.dependency.DependencyRegisterService;
import com.fintech.qa.csa.exception.ExceptionRecord;
import com.fintech.qa.csa.execution.Execution;
import com.fintech.qa.csa.execution.ExecutionService;
import com.fintech.qa.csa.execution.ModuleName;
import com.fintech.qa.csa.execution.ModuleRun;
import com.fintech.qa.csa.execution.RuleSummary;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * QA assistance: structured bug reports, missing-edge-case analysis and test-scenario generation.
 * The deterministic parts always work; Claude (when enabled) only adds advisory suggestions on top.
 */
@Service
public class QaAssistService {

    /** Short descriptions of the platform's rule ids (from docs/04-validation-rule-catalogue.md). */
    static final Map<String, String> RULES = new LinkedHashMap<>();

    static {
        RULES.put("TXN-001", "Transaction ID present");
        RULES.put("TXN-002", "RRN present where required and in the configured format");
        RULES.put("TXN-003", "Merchant ID present");
        RULES.put("TXN-003F", "Merchant ID format");
        RULES.put("TXN-004", "Merchant name present");
        RULES.put("TXN-004C", "One merchant name per MID");
        RULES.put("TXN-005", "Transaction amount valid, positive, within currency precision");
        RULES.put("TXN-006", "Net amount = transaction amount − configured deductions");
        RULES.put("TXN-007", "Processor in the configured list");
        RULES.put("TXN-008", "Transaction type valid");
        RULES.put("TXN-009", "Transaction status valid");
        RULES.put("TXN-010", "Scheme status valid");
        RULES.put("TXN-011", "Settlement status valid");
        RULES.put("TXN-012", "Payment release status valid");
        RULES.put("TXN-013", "ARN present where required and in the configured format");
        RULES.put("TXN-014", "No duplicate transaction for the duplicate key");
        RULES.put("TXN-015", "Records counted in source = records extracted");
        RULES.put("TXN-016", "Status classifiable as success / failed / pending");
        RULES.put("TXN-017", "Hold transactions not settled or released");
        RULES.put("TXN-TYPE-AMOUNT", "Monetary amounts not stored as floating point");
        RULES.put("TXN-TOTALS", "Stream totals equal database aggregation totals");
        RULES.put("ACC-MISSING", "Accounting entry exists for every expected TT code");
        RULES.put("ACC-DUPLICATE", "No duplicate accounting entries");
        RULES.put("ACC-TTCODE", "TT code matches the approved mapping");
        RULES.put("ACC-DEBIT-LEDGER", "Debit ledger matches the TT master");
        RULES.put("ACC-CREDIT-LEDGER", "Credit ledger matches the TT master");
        RULES.put("ACC-DEBIT-AMOUNT", "Debit amount matches the expected amount");
        RULES.put("ACC-CREDIT-AMOUNT", "Credit amount matches the expected amount");
        RULES.put("ACC-STATUS", "Accounting status successful");
        RULES.put("ACC-COUNT", "Accounting entry count as expected");
        RULES.put("ACC-INELIGIBLE", "No accounting for ineligible transactions");
        RULES.put("ACC-ORPHAN", "No accounting entry without a C&S transaction");
        RULES.put("ACC-BALANCE", "General ledger total debit = total credit");
        RULES.put("INV-MISSING", "Every expected report / file generated");
        RULES.put("INV-DUPLICATE", "No duplicate report / file");
        RULES.put("INV-UNEXPECTED", "No unexpected report / file");
        RULES.put("INV-DELAYED", "Generated before the cut-off");
        RULES.put("INV-STATUS", "Processed successfully");
        RULES.put("INV-FLAG", "File flag valid");
        RULES.put("INV-EMPTY", "Not empty unless allowed");
        RULES.put("INV-COUNT", "Record count equals trailer count");
        RULES.put("INV-REJECTED", "No rejected records");
        RULES.put("INV-SEQUENCE", "File sequence continuous and unique");
        RULES.put("RC-MISSING_IN_RIGHT", "Left record has a counterpart");
        RULES.put("RC-MISSING_IN_LEFT", "Right record has a counterpart");
        RULES.put("RC-DUPLICATE_LEFT", "No duplicate key on the left side");
        RULES.put("RC-DUPLICATE_RIGHT", "No duplicate key on the right side");
        RULES.put("RC-AMOUNT_MISMATCH", "Matched amounts agree within tolerance");
        RULES.put("RC-CURRENCY_MISMATCH", "Matched currencies agree");
        RULES.put("RC-KEY-INCOMPLETE", "Matching key fields present");
        RULES.put("INV-NAME-TIMESTAMP", "Timestamp in the file name agrees with the generation date/time");
        RULES.put("INV-FLAG-NAME", "File flag agrees with the file name (e.g. OUTGOING_MC on MASTER files)");
        RULES.put("INV-COMPANION", "Companion files generated together (e.g. .ipm with .blk)");
        RULES.put("OFD-RECORD-COUNT", "Outgoing file record count equals the records written");
        RULES.put("OFD-AMOUNT-TOTAL", "Outgoing file control amount equals the sum of its records");
        RULES.put("OFD-UNKNOWN-FILE", "Outgoing records reference an existing outgoing file");
        RULES.put("JV-TRIGGERED", "Journal voucher generated for the scheme file");
        RULES.put("JV-STATUS", "Journal voucher completed");
        RULES.put("JV-FLAG", "File flag agrees with the journal voucher name");
        RULES.put("JV-SCHEME", "Scheme agrees with the journal voucher name");
        RULES.put("JV-DUPLICATE-NAME", "Journal voucher name not reused for different files");
        RULES.put("JV-DUPLICATE-FILE", "One journal voucher record per file");
        RULES.put("JV-MISSING", "Every processed scheme file has a journal voucher");
        RULES.put("BDF-GENERATED", "BDF generated for the UPI file");
        RULES.put("BDF-FILE-DATE", "File date agrees with the date in the file name");
        RULES.put("BDF-PROCESSED-ORDER", "Processed on or after the file date");
        RULES.put("BDF-DUPLICATE", "UPI file listed once");
        RULES.put("BDF-MISSING", "Every UPI MSR file has a BDF record");
        RULES.put("ACC-LEDGER-ROLLFORWARD", "Ledger opening + debits - credits equals the closing balance");
        RULES.put("ACC-LEDGER-OPENING", "Ledger opening balance carries forward the previous closing balance");
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    private final MongoTemplate app;
    private final ExecutionService executions;
    private final PlatformConfigLoader config;
    private final DependencyRegisterService dependencies;
    private final ClaudeAssistant claude;

    public QaAssistService(MongoTemplate app, ExecutionService executions, PlatformConfigLoader config,
                           DependencyRegisterService dependencies, ClaudeAssistant claude) {
        this.app = app;
        this.executions = executions;
        this.config = config;
        this.dependencies = dependencies;
        this.claude = claude;
    }

    public Map<String, Object> status() {
        return Map.of("ai", claude.status(), "model", claude.model(),
                "note", "AI output is advisory and labelled; deterministic validation results are never changed by AI.");
    }

    // ------------------------------------------------------------------------------------------- bug reports

    public Map<String, Object> bugReport(String exceptionId) {
        ExceptionRecord e = app.findById(exceptionId, ExceptionRecord.class);
        if (e == null) return null;
        Execution exe = executions.get(e.executionId);
        Map<String, Object> r = new LinkedHashMap<>();
        String rule = RULES.getOrDefault(e.ruleId, e.ruleId);
        r.put("title", "[" + e.module + "][" + e.ruleId + "] " + e.failureReason
                + (e.transactionId != null ? " – txn " + e.transactionId : ""));
        r.put("type", "Bug");
        r.put("priority", priority(e.severity));
        r.put("severity", e.severity);
        r.put("component", e.module);
        r.put("labels", List.of("cs-accounting-validation", String.valueOf(e.module).toLowerCase(), e.ruleId));
        r.put("environment", Map.of(
                "dataSource", exe == null ? "unknown" : String.valueOf(exe.dataSource),
                "businessDate", String.valueOf(e.businessDate),
                "configuration", exe == null ? "unknown" : String.valueOf(exe.configLabel)));
        r.put("summary", "Validation rule " + e.ruleId + " (" + rule + ") failed for "
                + (e.transactionId != null ? "transaction " + e.transactionId : "a dataset-level check")
                + (e.processor != null ? " processed by " + e.processor : "") + ".");
        List<String> steps = new ArrayList<>();
        steps.add("Open execution " + e.executionId + " (business date " + e.businessDate + ") in the validation platform.");
        steps.add("Locate the source record: collection '" + e.collection + "'" + (e.documentId != null ? ", document id " + e.documentId : "") + ".");
        if (e.transactionId != null) steps.add("Open the lifecycle drill-down for transaction " + e.transactionId + ".");
        steps.add("Check field '" + e.field + "' against rule " + e.ruleId + ": " + rule + ".");
        r.put("stepsToReproduce", steps);
        r.put("expectedResult", e.expectedValue);
        r.put("actualResult", e.actualValue);
        r.put("references", Map.of("transactionId", String.valueOf(e.transactionId), "rrn", String.valueOf(e.rrn),
                "arn", String.valueOf(e.arn), "exceptionId", e.id, "ruleSource", String.valueOf(e.ruleSource)));
        r.put("evidence", e.evidence);
        r.put("markdown", markdown(r));
        return r;
    }

    private static String priority(Severity s) {
        if (s == null) return "Medium";
        return switch (s) {
            case CRITICAL -> "Highest";
            case HIGH -> "High";
            case MEDIUM -> "Medium";
            default -> "Low";
        };
    }

    @SuppressWarnings("unchecked")
    private static String markdown(Map<String, Object> r) {
        StringBuilder sb = new StringBuilder();
        sb.append("## ").append(r.get("title")).append("\n\n");
        sb.append("**Priority:** ").append(r.get("priority")).append(" | **Severity:** ").append(r.get("severity"))
                .append(" | **Component:** ").append(r.get("component")).append("\n\n");
        sb.append("### Summary\n").append(r.get("summary")).append("\n\n");
        sb.append("### Environment\n");
        ((Map<String, Object>) r.get("environment")).forEach((k, v) -> sb.append("- ").append(k).append(": ").append(v).append("\n"));
        sb.append("\n### Steps to reproduce\n");
        int i = 1;
        for (String s : (List<String>) r.get("stepsToReproduce")) sb.append(i++).append(". ").append(s).append("\n");
        sb.append("\n### Expected result\n").append(r.get("expectedResult")).append("\n\n");
        sb.append("### Actual result\n").append(r.get("actualResult")).append("\n\n");
        sb.append("### References\n");
        ((Map<String, Object>) r.get("references")).forEach((k, v) -> sb.append("- ").append(k).append(": ").append(v).append("\n"));
        return sb.toString();
    }

    public Map<String, Object> enrichBugReport(String exceptionId) {
        Map<String, Object> report = bugReport(exceptionId);
        if (report == null) return null;
        Map<String, Object> out = new LinkedHashMap<>(report);
        ClaudeAssistant.Reply reply = claude.complete(
                "You are a QA analyst for a payments clearing, settlement and accounting platform. Given a structured bug "
                        + "report produced by deterministic validation, write: (1) a likely root-cause hypothesis list, (2) what to "
                        + "check next, (3) the business impact. Do not change or dispute the validation result itself. Be concise.",
                (String) report.get("markdown"));
        out.put("aiAnalysis", Map.of("generatedBy", "AI (advisory)", "model", reply.model(), "ok", reply.ok(),
                "text", reply.ok() ? reply.text() : reply.error()));
        return out;
    }

    // ------------------------------------------------------------------------------------------- edge cases

    @SuppressWarnings("unchecked")
    public Map<String, Object> missingEdgeCases(String executionId) {
        Execution e = executionId == null ? executions.latest() : executions.get(executionId);
        PlatformConfig c = config.get();
        List<Map<String, Object>> findings = new ArrayList<>();
        dependencies.register().stream().filter(d -> d.state() != DependencyRegisterService.State.SATISFIED)
                .forEach(d -> findings.add(finding("DEPENDENCY", d.blocks(), d.id() + " " + d.name() + ": " + d.detail(),
                        "Supply the missing input; until then the affected rules report NOT_CONFIGURED.")));
        if (e != null) {
            for (ModuleRun m : e.modules) {
                for (RuleSummary s : m.rules.values()) {
                    long nc = s.get(RuleOutcome.NOT_CONFIGURED) + s.get(RuleOutcome.NEEDS_CLARIFICATION);
                    if (nc > 0) {
                        findings.add(finding("UNVALIDATED_RULE", m.module.name(), s.ruleId + " could not run for " + nc
                                + " record(s): " + s.note, "Configure the rule so these records are actually validated."));
                    }
                    long fail = s.get(RuleOutcome.FAIL);
                    long pass = s.get(RuleOutcome.PASS);
                    if (pass > 0 && fail == 0 && m.module != ModuleName.SCHEME_SPEC) {
                        findings.add(finding("NEGATIVE_TEST_GAP", m.module.name(), s.ruleId + " (" + RULES.getOrDefault(s.ruleId, "")
                                        + ") passed " + pass + " time(s) and never failed in this execution",
                                "Add a negative test record that violates " + s.ruleId + " to prove the check can fail."));
                    }
                }
            }
            ModuleRun txn = e.module(ModuleName.TRANSACTION);
            if (txn != null && txn.metrics.get("byCategory") instanceof Map<?, ?> cats) {
                Set<String> seen = new TreeSet<>((Set<String>) cats.keySet());
                for (String cat : seen) {
                    if (!c.transactionRules.rrnRules.containsKey(cat) && !c.transactionRules.rrnRules.containsKey("*")) {
                        findings.add(finding("DATA_NOT_COVERED", "TRANSACTION", "Category '" + cat + "' appears in data but has no RRN rule",
                                "Add an rrnRules entry for '" + cat + "'."));
                    }
                }
                if (!c.transactionRules.categoriesInScope.isEmpty()) {
                    seen.stream().filter(x -> !c.transactionRules.categoriesInScope.contains(x)).forEach(x -> findings.add(
                            finding("DATA_NOT_COVERED", "TRANSACTION", "Category '" + x + "' is out of scope and is skipped",
                                    "Confirm it should not be validated.")));
                }
            }
            if (txn != null && txn.metrics.get("byProcessor") instanceof Map<?, ?> procs) {
                for (Object p : procs.keySet()) {
                    if (!c.transactionRules.processors.isEmpty() && !c.transactionRules.processors.contains(p.toString())) {
                        findings.add(finding("DATA_NOT_COVERED", "TRANSACTION", "Processor '" + p + "' appears in data but is not configured",
                                "Confirm whether it is a new processor (add it) or a data defect (TXN-007 exceptions)."));
                    }
                }
            }
        }
        for (String scenario : List.of(
                "Partial clearing and multiple presentments for one authorization",
                "Refund larger than the original transaction",
                "Reversal received after clearing",
                "Transaction exactly at the business-date boundary (00:00:00 in the business timezone)",
                "Cross-border transaction with a currency that has 0 or 3 decimal places",
                "Late presentment beyond the configured window",
                "File re-sent with the same sequence number",
                "Report generated exactly at the cut-off minute",
                "Hold released on a later business date and then settled")) {
            findings.add(finding("STANDARD_EDGE_CASE", "LIFECYCLE", scenario,
                    "Add a synthetic record for this scenario and verify the expected classification."));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("executionId", e == null ? null : e.id);
        out.put("findings", findings);
        return out;
    }

    private static Map<String, Object> finding(String type, String area, String finding, String suggestion) {
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("type", type);
        f.put("area", area);
        f.put("finding", finding);
        f.put("suggestion", suggestion);
        return f;
    }

    // ------------------------------------------------------------------------------------------- scenarios

    public Map<String, Object> scenarios(String requirement, String module) {
        List<Map<String, Object>> baseline = new ArrayList<>();
        String prefix = module == null ? null : switch (module) {
            case "TRANSACTION" -> "TXN-";
            case "ACCOUNTING" -> "ACC-";
            case "REPORTS", "INCOMING_FILES", "OUTGOING_FILES" -> "INV-";
            case "RECONCILIATION", "AUTH_CLEARING", "SETTLEMENT" -> "RC-";
            case "OUTGOING_FILE_DATA" -> "OFD-";
            case "JOURNAL_VOUCHER" -> "JV-";
            case "UPI_BDF" -> "BDF-";
            default -> null;
        };
        int n = 1;
        for (Map.Entry<String, String> r : RULES.entrySet()) {
            if (prefix != null && !r.getKey().startsWith(prefix)) continue;
            baseline.add(scenario("TS-" + n++, r.getKey(), "Positive", "Record satisfies: " + r.getValue(),
                    "Rule " + r.getKey() + " = PASS; no exception raised"));
            baseline.add(scenario("TS-" + n++, r.getKey(), "Negative", "Record violates: " + r.getValue(),
                    "Rule " + r.getKey() + " = FAIL; exception with expected/actual values and evidence"));
            baseline.add(scenario("TS-" + n++, r.getKey(), "Not configured", "Remove the configuration this rule needs",
                    "Rule " + r.getKey() + " = NOT_CONFIGURED; execution INCOMPLETE, never SUCCESS"));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("baselineScenarios", baseline);
        if (requirement != null && !requirement.isBlank()) {
            ClaudeAssistant.Reply reply = claude.complete(
                    "You are a senior QA engineer for a card / UPI payments clearing, settlement, reconciliation and accounting "
                            + "platform. Convert the requirement into test scenarios. Return ONLY a JSON array; each item has: id, title, "
                            + "type (Positive|Negative|Boundary|Duplicate|Missing|Edge), preconditions, steps (array), expectedResult, "
                            + "priority (High|Medium|Low). Include missing edge cases the requirement does not state explicitly. "
                            + "Do not invent scheme specification values; write 'per approved specification' instead.",
                    "Module: " + (module == null ? "any" : module) + "\nRequirement:\n" + requirement);
            Map<String, Object> ai = new LinkedHashMap<>();
            ai.put("generatedBy", "AI (advisory)");
            ai.put("model", reply.model());
            ai.put("ok", reply.ok());
            if (reply.ok()) {
                ai.put("scenarios", parseJsonArray(reply.text()));
                ai.put("raw", reply.text());
            } else {
                ai.put("error", reply.error());
            }
            out.put("ai", ai);
        }
        return out;
    }

    static Object parseJsonArray(String text) {
        if (text == null) return List.of();
        int start = text.indexOf('[');
        int end = text.lastIndexOf(']');
        if (start < 0 || end <= start) return List.of();
        try {
            return JSON.readValue(text.substring(start, end + 1), new TypeReference<List<Map<String, Object>>>() { });
        } catch (Exception e) {
            return List.of();
        }
    }

    private static Map<String, Object> scenario(String id, String rule, String type, String given, String expected) {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("id", id);
        s.put("ruleId", rule);
        s.put("type", type);
        s.put("given", given);
        s.put("expectedResult", expected);
        return s;
    }
}
