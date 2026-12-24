package com.fintech.qa.csa.execution;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** One validation execution (stored in the application database). */
@Document("executions")
public class Execution {
    @Id
    public String id;
    public LocalDate businessDate;
    /** Environment code (QA, UAT, …) the execution read from; null when configured by environment variables. */
    public String environment;
    public String trigger;
    public String triggeredBy;
    public String dataSource;
    public String configLabel;
    public Instant startedAt;
    public Instant endedAt;
    public ExecutionStatus status = ExecutionStatus.RUNNING;
    public List<ModuleRun> modules = new ArrayList<>();

    public long totalFetched() {
        return modules.stream().mapToLong(m -> m.fetched).sum();
    }

    public long totalProcessed() {
        return modules.stream().mapToLong(m -> m.processed).sum();
    }

    public long totalSkipped() {
        return modules.stream().mapToLong(m -> m.skipped).sum();
    }

    public long totalPassed() {
        return modules.stream().mapToLong(m -> m.recordsPassed).sum();
    }

    public long totalFailed() {
        return modules.stream().mapToLong(m -> m.recordsFailed).sum();
    }

    public ModuleRun module(ModuleName name) {
        return modules.stream().filter(m -> m.module == name).findFirst().orElse(null);
    }
}
