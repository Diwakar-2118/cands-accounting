package com.fintech.qa.csa.execution;

import com.fintech.qa.csa.core.RuleOutcome;
import com.fintech.qa.csa.core.RuleResult;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Accounting of one module within an execution. Enforces: fetched = processed + skipped, every skip has a reason,
 * pre-count equals fetched, no required configuration missing – otherwise the module is INCOMPLETE.
 */
public class ModuleRun {
    public ModuleName module;
    public ExecutionStatus status = ExecutionStatus.RUNNING;
    public Instant startedAt = Instant.now();
    public Instant endedAt;
    public List<String> sourceCollections = new ArrayList<>();

    /** Count of matching source documents measured before extraction; null if not measured. */
    public Long expectedCount;
    public long fetched;
    public long processed;
    public long skipped;
    public Map<String, Long> skipReasons = new LinkedHashMap<>();

    /** Records with no FAIL/ERROR result. */
    public long recordsPassed;
    /** Records with at least one FAIL/ERROR result. */
    public long recordsFailed;
    /** Records that had at least one NOT_CONFIGURED / NEEDS_CLARIFICATION result (not fully validated). */
    public long recordsNotFullyValidated;
    public long exceptionsRaised;

    public Map<String, RuleSummary> rules = new LinkedHashMap<>();
    /** Reasons the module cannot be complete (missing source, mapping, configuration, count drift…). */
    public List<String> blockingIssues = new ArrayList<>();
    public List<String> notes = new ArrayList<>();
    /** Module-specific figures (totals as exact decimal strings, breakdowns, inventory rows…). */
    public Map<String, Object> metrics = new LinkedHashMap<>();

    public ModuleRun() {
    }

    public ModuleRun(ModuleName module) {
        this.module = module;
    }

    public void skip(String reason) {
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("A skipped record must have a reason");
        }
        skipped++;
        skipReasons.merge(reason, 1L, Long::sum);
    }

    public void record(RuleResult r) {
        rules.computeIfAbsent(r.ruleId(), RuleSummary::new).add(r.outcome(), r.message());
    }

    /** Registers the outcome of all rules for one processed record. */
    public void recordOutcome(List<RuleResult> results) {
        processed++;
        boolean defect = false;
        boolean gap = false;
        for (RuleResult r : results) {
            record(r);
            defect |= r.outcome().isDefect();
            gap |= r.outcome() == RuleOutcome.NOT_CONFIGURED || r.outcome() == RuleOutcome.NEEDS_CLARIFICATION;
        }
        if (defect) {
            recordsFailed++;
        } else {
            recordsPassed++;
        }
        if (gap) {
            recordsNotFullyValidated++;
        }
    }

    public void block(String issue) {
        blockingIssues.add(issue);
    }

    /** Computes the final status. Must be called exactly once at the end of the module. */
    public ModuleRun finish() {
        endedAt = Instant.now();
        if (fetched != processed + skipped) {
            block("Completeness equation violated: fetched=" + fetched + " processed=" + processed + " skipped=" + skipped);
        }
        if (expectedCount != null && expectedCount != fetched) {
            block("Source count drift: counted " + expectedCount + " matching documents but fetched " + fetched);
        }
        long unconfiguredRules = rules.values().stream()
                .filter(s -> s.get(RuleOutcome.NOT_CONFIGURED) > 0 || s.get(RuleOutcome.NEEDS_CLARIFICATION) > 0)
                .count();
        if (unconfiguredRules > 0) {
            block(unconfiguredRules + " rule(s) could not be evaluated (NOT_CONFIGURED / NEEDS_CLARIFICATION)");
        }
        long errors = rules.values().stream().mapToLong(s -> s.get(RuleOutcome.ERROR)).sum();
        long failures = rules.values().stream().mapToLong(s -> s.get(RuleOutcome.FAIL)).sum();
        if (!blockingIssues.isEmpty() || errors > 0) {
            status = ExecutionStatus.INCOMPLETE;
        } else if (failures > 0 || recordsFailed > 0) {
            status = ExecutionStatus.COMPLETED_WITH_FAILURES;
        } else {
            status = ExecutionStatus.SUCCESS;
        }
        return this;
    }

    public ModuleRun failWith(Throwable t) {
        endedAt = Instant.now();
        block("Module aborted: " + t.getClass().getSimpleName() + ": " + t.getMessage());
        status = ExecutionStatus.FAILED;
        return this;
    }
}
