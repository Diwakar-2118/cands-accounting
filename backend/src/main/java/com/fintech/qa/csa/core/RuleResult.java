package com.fintech.qa.csa.core;

/**
 * Result of evaluating one rule against one record (or one dataset).
 *
 * @param field logical field the rule looked at, if any
 */
public record RuleResult(String ruleId, RuleOutcome outcome, Severity severity, String field,
                         String expected, String actual, String message) {

    public static RuleResult pass(String ruleId) {
        return new RuleResult(ruleId, RuleOutcome.PASS, Severity.INFO, null, null, null, null);
    }

    public static RuleResult notConfigured(String ruleId, String what) {
        return new RuleResult(ruleId, RuleOutcome.NOT_CONFIGURED, Severity.INFO, null, null, null,
                "Not configured: " + what);
    }

    public static RuleResult notApplicable(String ruleId, String why) {
        return new RuleResult(ruleId, RuleOutcome.NOT_APPLICABLE, Severity.INFO, null, null, null, why);
    }

    public static RuleResult fail(String ruleId, Severity severity, String field, String expected, String actual,
                                  String message) {
        return new RuleResult(ruleId, RuleOutcome.FAIL, severity, field, expected, actual, message);
    }

    public static RuleResult error(String ruleId, String field, String message) {
        return new RuleResult(ruleId, RuleOutcome.ERROR, Severity.HIGH, field, null, null, message);
    }
}
