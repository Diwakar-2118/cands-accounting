package com.fintech.qa.csa.modules.scheme;

import com.fintech.qa.csa.core.RecordView;
import com.fintech.qa.csa.core.RuleOutcome;
import com.fintech.qa.csa.core.RuleResult;
import com.fintech.qa.csa.core.Severity;

import java.util.Currency;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/** Applies one specification rule to one scheme record. Pure. */
public class SpecEngine {

    private final Map<String, Pattern> patterns = new ConcurrentHashMap<>();

    public RuleResult apply(SpecRule rule, RecordView v) {
        if (rule.status == SpecRule.Status.NEEDS_CLARIFICATION) {
            return new RuleResult(rule.id, RuleOutcome.NEEDS_CLARIFICATION, Severity.INFO, rule.field, null, null,
                    rule.description != null ? rule.description : "Specification requires clarification");
        }
        if (!rule.messageTypes.isEmpty()) {
            String mt = v.str("messageType");
            if (mt == null || !rule.messageTypes.contains(mt)) {
                return RuleResult.notApplicable(rule.id, "message type " + mt + " not in scope");
            }
        }
        if (!v.mapped(rule.field)) {
            return RuleResult.notConfigured(rule.id, "mapping for spec field " + rule.field);
        }
        Severity sev = Severity.valueOf(rule.severity);
        String value = v.str(rule.field);
        String src = rule.source == null ? "" : " [" + rule.source + "]";
        switch (rule.check) {
            case PRESENCE:
                return value == null ? fail(rule, sev, "present", "missing", "Mandatory field missing" + src) : RuleResult.pass(rule.id);
            case CONDITIONAL_PRESENCE: {
                String cond = v.str(rule.conditionField);
                if (cond == null || !rule.conditionValues.contains(cond)) {
                    return RuleResult.notApplicable(rule.id, "condition not met");
                }
                return value == null ? fail(rule, sev, "present when " + rule.conditionField + " in " + rule.conditionValues, "missing",
                        "Conditional field missing" + src) : RuleResult.pass(rule.id);
            }
            default:
                break;
        }
        if (value == null) {
            return RuleResult.notApplicable(rule.id, "field absent (presence checked by a separate rule)");
        }
        return switch (rule.check) {
            case LENGTH_FIXED -> value.length() == rule.length ? RuleResult.pass(rule.id)
                    : fail(rule, sev, "length " + rule.length, "length " + value.length(), "Invalid field length" + src);
            case LENGTH_MAX -> value.length() <= rule.maxLength ? RuleResult.pass(rule.id)
                    : fail(rule, sev, "max length " + rule.maxLength, "length " + value.length(), "Field too long" + src);
            case LENGTH_RANGE -> value.length() >= rule.minLength && value.length() <= rule.maxLength ? RuleResult.pass(rule.id)
                    : fail(rule, sev, "length " + rule.minLength + ".." + rule.maxLength, "length " + value.length(), "Invalid field length" + src);
            case FORMAT_REGEX -> patterns.computeIfAbsent(rule.regex, Pattern::compile).matcher(value).matches() ? RuleResult.pass(rule.id)
                    : fail(rule, sev, "matches " + rule.regex, value, "Invalid field format" + src);
            case VALID_VALUES -> rule.values.contains(value) ? RuleResult.pass(rule.id)
                    : fail(rule, sev, "one of " + rule.values, value, "Invalid code value" + src);
            case NUMERIC -> value.chars().allMatch(Character::isDigit) ? RuleResult.pass(rule.id)
                    : fail(rule, sev, "numeric", value, "Field must be numeric" + src);
            case CURRENCY_ISO -> isCurrency(value) ? RuleResult.pass(rule.id)
                    : fail(rule, sev, "ISO 4217 code", value, "Invalid currency code" + src);
            default -> RuleResult.error(rule.id, rule.field, "Unsupported check " + rule.check);
        };
    }

    private static boolean isCurrency(String v) {
        if (v.chars().allMatch(Character::isDigit)) {
            int n = Integer.parseInt(v);
            return Currency.getAvailableCurrencies().stream().anyMatch(c -> c.getNumericCode() == n);
        }
        try {
            Currency.getInstance(v);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static RuleResult fail(SpecRule rule, Severity sev, String expected, String actual, String msg) {
        return RuleResult.fail(rule.id, sev, rule.field, expected, actual, msg);
    }
}
