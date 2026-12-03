package com.fintech.qa.csa.execution;

/** Ordered from best to worst; an execution takes the worst status of its modules. */
public enum ExecutionStatus {
    RUNNING,
    SUCCESS,
    COMPLETED_WITH_FAILURES,
    INCOMPLETE,
    FAILED;

    public static ExecutionStatus worst(ExecutionStatus a, ExecutionStatus b) {
        if (a == null) return b;
        if (b == null) return a;
        return a.ordinal() >= b.ordinal() ? a : b;
    }
}
