package com.fintech.qa.csa.core;

/**
 * Outcome of a single rule evaluation. Only {@link #PASS} counts as passed.
 * {@link #NOT_CONFIGURED} and {@link #NEEDS_CLARIFICATION} must never be reported as success.
 */
public enum RuleOutcome {
    PASS,
    FAIL,
    NOT_CONFIGURED,
    NOT_APPLICABLE,
    NEEDS_CLARIFICATION,
    ERROR;

    public boolean isDefect() {
        return this == FAIL || this == ERROR;
    }
}
