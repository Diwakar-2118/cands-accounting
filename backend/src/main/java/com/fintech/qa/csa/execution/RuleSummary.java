package com.fintech.qa.csa.execution;

import com.fintech.qa.csa.core.RuleOutcome;

import java.util.EnumMap;
import java.util.Map;

/** Per-rule outcome counters for one module run. */
public class RuleSummary {
    public String ruleId;
    public String description;
    public Map<RuleOutcome, Long> counts = new EnumMap<>(RuleOutcome.class);
    /** Why the rule could not run (for NOT_CONFIGURED), first message seen. */
    public String note;

    public RuleSummary() {
    }

    public RuleSummary(String ruleId) {
        this.ruleId = ruleId;
    }

    public void add(RuleOutcome outcome, String message) {
        counts.merge(outcome, 1L, Long::sum);
        if (note == null && message != null && (outcome == RuleOutcome.NOT_CONFIGURED || outcome == RuleOutcome.NEEDS_CLARIFICATION)) {
            note = message;
        }
    }

    public long get(RuleOutcome o) {
        return counts.getOrDefault(o, 0L);
    }
}
