package com.fintech.qa.csa.modules.transaction;

import com.fintech.qa.csa.config.PlatformConfig.HoldRules;
import com.fintech.qa.csa.config.PlatformConfig.ReferenceRule;
import com.fintech.qa.csa.config.PlatformConfig.StatusClassification;
import com.fintech.qa.csa.config.PlatformConfig.StatusConsistencyRule;
import com.fintech.qa.csa.config.PlatformConfig.TransactionRules;
import com.fintech.qa.csa.core.MoneyReader;
import com.fintech.qa.csa.core.MoneyValue;
import com.fintech.qa.csa.core.RecordView;
import com.fintech.qa.csa.core.RuleResult;
import com.fintech.qa.csa.core.Severity;
import org.bson.types.Decimal128;
import org.bson.types.ObjectId;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Currency;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Record-level transaction rules TXN-001 … TXN-017 (see docs/04-validation-rule-catalogue.md).
 * Pure: no I/O. Dataset-level rules (duplicates, counts, totals) live in {@link TransactionModule}.
 */
public class TransactionRuleEngine {

    public static final String STATUS_SUCCESS = "SUCCESS";
    public static final String STATUS_FAILED = "FAILED";
    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_UNCLASSIFIED = "UNCLASSIFIED";

    private final TransactionRules rules;
    private final Map<String, Pattern> patterns = new ConcurrentHashMap<>();

    public TransactionRuleEngine(TransactionRules rules) {
        this.rules = rules == null ? new TransactionRules() : rules;
    }

    public List<RuleResult> evaluate(RecordView v) {
        List<RuleResult> out = new ArrayList<>();
        String category = v.str("category");

        out.add(transactionId(v));
        out.add(reference("TXN-002", "rrn", rules.rrnRules, category, v));
        out.add(midPresence(v));
        out.add(midFormat(v));
        out.add(merchantName(v));
        out.addAll(amount(v, category));
        out.add(netAmount(v));
        out.add(processor(v));
        out.add(validValue("TXN-008", "transactionType", category, v, Severity.MEDIUM));
        out.add(validValue("TXN-009", "transactionStatus", category, v, Severity.HIGH));
        out.add(validValue("TXN-010", "schemeStatus", category, v, Severity.MEDIUM));
        out.add(validValue("TXN-011", "settlementStatus", category, v, Severity.HIGH));
        out.add(validValue("TXN-012", "paymentReleaseStatus", category, v, Severity.HIGH));
        out.add(reference("TXN-013", "arn", rules.arnRules, category, v));
        out.add(statusClassificationRule(v));
        out.add(hold(v, category));
        out.addAll(statusConsistency(v));
        out.addAll(bsonTypes(v));
        return out;
    }

    // ---------------------------------------------------------------------------------------- rules

    RuleResult transactionId(RecordView v) {
        if (!v.mapped("transactionId")) {
            return RuleResult.notConfigured("TXN-001", "mapping for logical field transactionId");
        }
        return v.str("transactionId") == null
                ? RuleResult.fail("TXN-001", Severity.CRITICAL, "transactionId", "non-blank", "missing", "Transaction ID is missing")
                : RuleResult.pass("TXN-001");
    }

    RuleResult reference(String ruleId, String field, Map<String, ReferenceRule> byCategory, String category, RecordView v) {
        if (!v.mapped(field)) {
            return RuleResult.notConfigured(ruleId, "mapping for logical field " + field);
        }
        ReferenceRule rule = byCategory == null ? null
                : (category != null && byCategory.containsKey(category) ? byCategory.get(category) : byCategory.get("*"));
        if (rule == null) {
            return RuleResult.notConfigured(ruleId, field.toUpperCase() + " rule for category " + category + " (DEP-11)");
        }
        String value = v.str(field);
        if (value == null) {
            return rule.required
                    ? RuleResult.fail(ruleId, Severity.HIGH, field, "present for category " + category, "missing",
                    field.toUpperCase() + " is required for category " + category + " but missing")
                    : RuleResult.notApplicable(ruleId, field.toUpperCase() + " not required for " + category);
        }
        if (rule.pattern != null && !pattern(rule.pattern).matcher(value).matches()) {
            return RuleResult.fail(ruleId, Severity.HIGH, field, "matches " + rule.pattern, value,
                    field.toUpperCase() + " format invalid for category " + category);
        }
        return RuleResult.pass(ruleId);
    }

    RuleResult midPresence(RecordView v) {
        if (!v.mapped("mid")) {
            return RuleResult.notConfigured("TXN-003", "mapping for logical field mid");
        }
        return v.str("mid") == null
                ? RuleResult.fail("TXN-003", Severity.HIGH, "mid", "non-blank", "missing", "Merchant ID is missing")
                : RuleResult.pass("TXN-003");
    }

    RuleResult midFormat(RecordView v) {
        if (rules.midPattern == null || rules.midPattern.isBlank()) {
            return RuleResult.notConfigured("TXN-003F", "midPattern");
        }
        String mid = v.str("mid");
        if (mid == null) {
            return RuleResult.notApplicable("TXN-003F", "MID missing (reported by TXN-003)");
        }
        return pattern(rules.midPattern).matcher(mid).matches()
                ? RuleResult.pass("TXN-003F")
                : RuleResult.fail("TXN-003F", Severity.HIGH, "mid", "matches " + rules.midPattern, mid, "MID format invalid");
    }

    RuleResult merchantName(RecordView v) {
        if (!v.mapped("merchantName")) {
            return RuleResult.notConfigured("TXN-004", "mapping for logical field merchantName");
        }
        return v.str("merchantName") == null
                ? RuleResult.fail("TXN-004", Severity.MEDIUM, "merchantName", "non-blank", "missing", "Merchant name is missing")
                : RuleResult.pass("TXN-004");
    }

    List<RuleResult> amount(RecordView v, String category) {
        List<RuleResult> out = new ArrayList<>();
        if (!v.mapped("transactionAmount")) {
            out.add(RuleResult.notConfigured("TXN-005", "mapping for logical field transactionAmount"));
            return out;
        }
        MoneyValue m = v.money("transactionAmount");
        if (m == null) {
            out.add(RuleResult.fail("TXN-005", Severity.CRITICAL, "transactionAmount", "present", "missing", "Transaction amount is missing"));
            return out;
        }
        if (m.floating()) {
            out.add(RuleResult.fail("TXN-TYPE-AMOUNT", Severity.MEDIUM, "transactionAmount", "Decimal128/string/integer minor units",
                    m.sourceType(), "Monetary amount stored as binary floating point"));
        } else {
            out.add(RuleResult.pass("TXN-TYPE-AMOUNT"));
        }
        if (!m.parseable()) {
            out.add(RuleResult.fail("TXN-005", Severity.CRITICAL, "transactionAmount", "decimal number",
                    String.valueOf(v.raw("transactionAmount")), "Transaction amount is not a valid number"));
            return out;
        }
        BigDecimal amt = m.value();
        boolean zeroAllowed = category != null && rules.zeroAmountAllowedCategories.contains(category);
        if (amt.signum() < 0 || (amt.signum() == 0 && !zeroAllowed)) {
            out.add(RuleResult.fail("TXN-005", Severity.CRITICAL, "transactionAmount", zeroAllowed ? ">= 0" : "> 0",
                    MoneyReader.format(amt), "Transaction amount out of range"));
            return out;
        }
        String ccy = v.str("currency");
        if (ccy != null) {
            try {
                int digits = Currency.getInstance(ccy).getDefaultFractionDigits();
                if (digits >= 0 && amt.stripTrailingZeros().scale() > digits) {
                    out.add(RuleResult.fail("TXN-005", Severity.HIGH, "transactionAmount",
                            "at most " + digits + " decimals for " + ccy, MoneyReader.format(amt),
                            "Amount has more decimals than the currency allows"));
                    return out;
                }
            } catch (IllegalArgumentException e) {
                out.add(RuleResult.fail("TXN-005", Severity.HIGH, "currency", "ISO 4217 code", ccy, "Unknown currency code"));
                return out;
            }
        }
        out.add(RuleResult.pass("TXN-005"));
        return out;
    }

    RuleResult netAmount(RecordView v) {
        if (rules.netAmountDeductionFields == null) {
            return RuleResult.notConfigured("TXN-006", "netAmountDeductionFields (net amount formula)");
        }
        if (!v.mapped("netAmount")) {
            return RuleResult.notConfigured("TXN-006", "mapping for logical field netAmount");
        }
        MoneyValue gross = v.money("transactionAmount");
        MoneyValue net = v.money("netAmount");
        if (gross == null || !gross.parseable()) {
            return RuleResult.notApplicable("TXN-006", "transaction amount invalid (reported by TXN-005)");
        }
        if (net == null || !net.parseable()) {
            return RuleResult.fail("TXN-006", Severity.HIGH, "netAmount", "valid decimal", String.valueOf(v.raw("netAmount")),
                    "Net amount missing or invalid");
        }
        BigDecimal expected = gross.value();
        for (String f : rules.netAmountDeductionFields) {
            MoneyValue d = v.money(f);
            if (d == null || !d.parseable()) {
                if (rules.treatMissingDeductionAsZero && d == null) {
                    continue;
                }
                return RuleResult.fail("TXN-006", Severity.HIGH, f, "valid decimal", String.valueOf(v.raw(f)),
                        "Deduction component " + f + " missing or invalid; net amount cannot be recomputed");
            }
            expected = expected.subtract(d.value());
        }
        return expected.compareTo(net.value()) == 0
                ? RuleResult.pass("TXN-006")
                : RuleResult.fail("TXN-006", Severity.HIGH, "netAmount", MoneyReader.format(expected),
                MoneyReader.format(net.value()), "Net amount differs from independently recomputed value");
    }

    RuleResult processor(RecordView v) {
        if (rules.processors == null || rules.processors.isEmpty()) {
            return RuleResult.notConfigured("TXN-007", "processors list");
        }
        String p = v.str("processorName");
        if (p == null) {
            return RuleResult.fail("TXN-007", Severity.HIGH, "processorName", "one of " + rules.processors, "missing", "Processor name missing");
        }
        return rules.processors.contains(p)
                ? RuleResult.pass("TXN-007")
                : RuleResult.fail("TXN-007", Severity.HIGH, "processorName", "one of " + rules.processors, p, "Unknown processor");
    }

    RuleResult validValue(String ruleId, String field, String category, RecordView v, Severity sev) {
        List<String> allowed = null;
        if (category != null && rules.validValuesByCategory.containsKey(category)) {
            allowed = rules.validValuesByCategory.get(category).get(field);
        }
        if (allowed == null) {
            allowed = rules.validValues.get(field);
        }
        if (allowed == null || allowed.isEmpty()) {
            return RuleResult.notConfigured(ruleId, "valid values for " + field + " (DEP-10)");
        }
        if (!v.mapped(field)) {
            return RuleResult.notConfigured(ruleId, "mapping for logical field " + field);
        }
        String value = v.str(field);
        if (value == null) {
            return RuleResult.fail(ruleId, sev, field, "one of " + allowed, "missing", field + " is missing");
        }
        return allowed.contains(value)
                ? RuleResult.pass(ruleId)
                : RuleResult.fail(ruleId, sev, field, "one of " + allowed, value, "Invalid " + field + " for category " + category);
    }

    public String classify(RecordView v) {
        StatusClassification c = rules.statusClassification;
        String s = v.str("transactionStatus");
        if (s == null || c == null) return STATUS_UNCLASSIFIED;
        if (c.success.contains(s)) return STATUS_SUCCESS;
        if (c.failed.contains(s)) return STATUS_FAILED;
        if (c.pending.contains(s)) return STATUS_PENDING;
        return STATUS_UNCLASSIFIED;
    }

    RuleResult statusClassificationRule(RecordView v) {
        if (rules.statusClassification == null || !rules.statusClassification.isConfigured()) {
            return RuleResult.notConfigured("TXN-016", "statusClassification (success / failed / pending values)");
        }
        return STATUS_UNCLASSIFIED.equals(classify(v))
                ? RuleResult.fail("TXN-016", Severity.LOW, "transactionStatus", "a classified status",
                String.valueOf(v.str("transactionStatus")), "Transaction status cannot be classified as success / failed / pending")
                : RuleResult.pass("TXN-016");
    }

    public boolean isHold(RecordView v, String category) {
        HoldRules h = rules.holdRules;
        if (h == null) return false;
        if (category != null && h.holdCategories.contains(category)) return true;
        if (h.holdFlagField != null) {
            Object flag = v.raw(h.holdFlagField);
            return Boolean.TRUE.equals(flag) || "true".equalsIgnoreCase(String.valueOf(flag));
        }
        return false;
    }

    RuleResult hold(RecordView v, String category) {
        HoldRules h = rules.holdRules;
        if (h == null || !h.isConfigured()) {
            return RuleResult.notConfigured("TXN-017", "holdRules");
        }
        if (!isHold(v, category)) {
            return RuleResult.notApplicable("TXN-017", "not a hold transaction");
        }
        String settlement = v.str("settlementStatus");
        if (settlement != null && h.forbiddenSettlementStatuses.contains(settlement)) {
            return RuleResult.fail("TXN-017", Severity.CRITICAL, "settlementStatus", "not in " + h.forbiddenSettlementStatuses,
                    settlement, "Hold transaction treated as settled");
        }
        String release = v.str("paymentReleaseStatus");
        if (release != null && h.forbiddenPaymentReleaseStatuses.contains(release)) {
            return RuleResult.fail("TXN-017", Severity.CRITICAL, "paymentReleaseStatus", "not in " + h.forbiddenPaymentReleaseStatuses,
                    release, "Hold transaction payment released");
        }
        return RuleResult.pass("TXN-017");
    }

    List<RuleResult> statusConsistency(RecordView v) {
        List<RuleResult> out = new ArrayList<>();
        for (StatusConsistencyRule r : rules.statusConsistencyRules) {
            String id = r.id == null ? "TXN-CROSS-STATUS" : r.id;
            String when = v.str(r.whenField);
            if (when == null || !r.whenValues.contains(when)) {
                out.add(RuleResult.notApplicable(id, "condition not met"));
                continue;
            }
            String then = v.str(r.thenField);
            if (then != null && r.forbiddenValues.contains(then)) {
                out.add(RuleResult.fail(id, Severity.valueOf(r.severity), r.thenField, "not in " + r.forbiddenValues, then,
                        r.description != null ? r.description : r.whenField + "=" + when + " is inconsistent with " + r.thenField + "=" + then));
            } else {
                out.add(RuleResult.pass(id));
            }
        }
        return out;
    }

    List<RuleResult> bsonTypes(RecordView v) {
        List<RuleResult> out = new ArrayList<>();
        Map<String, String> expected = v.mapping().expectedTypes;
        if (expected == null) return out;
        expected.forEach((field, type) -> {
            String id = "TXN-TYPE-" + field;
            Object raw = v.raw(field);
            if (raw == null) {
                out.add(RuleResult.notApplicable(id, "field absent"));
                return;
            }
            boolean ok = switch (type.toLowerCase()) {
                case "string" -> raw instanceof String;
                case "date" -> raw instanceof Date;
                case "decimal" -> raw instanceof Decimal128;
                case "int" -> raw instanceof Integer;
                case "long" -> raw instanceof Long;
                case "objectid" -> raw instanceof ObjectId;
                case "bool", "boolean" -> raw instanceof Boolean;
                default -> true;
            };
            out.add(ok ? RuleResult.pass(id)
                    : RuleResult.fail(id, Severity.MEDIUM, field, type, raw.getClass().getSimpleName(), "Unexpected BSON type"));
        });
        return out;
    }

    private Pattern pattern(String regex) {
        return patterns.computeIfAbsent(regex, Pattern::compile);
    }
}
