package com.fintech.qa.csa.exception;

import com.fintech.qa.csa.core.Severity;
import com.fintech.qa.csa.execution.ModuleName;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;

/** A failed validation with traceable evidence. Stored in the application database only. */
@Document("exceptions")
@CompoundIndex(name = "exec_module", def = "{'executionId': 1, 'module': 1}")
@CompoundIndex(name = "txn", def = "{'transactionId': 1, 'detectedAt': -1}")
public class ExceptionRecord {

    public enum Status { OPEN, ACKNOWLEDGED, RESOLVED, FALSE_POSITIVE }

    @Id
    public String id;
    public String executionId;
    public LocalDate businessDate;
    public ModuleName module;
    public String ruleId;
    public Severity severity;
    public String transactionId;
    public String rrn;
    public String arn;
    public String processor;
    public String paymentMethod;
    public String category;
    /** Physical collection and document id the evidence came from. */
    public String collection;
    public String documentId;
    public String field;
    public String expectedValue;
    public String actualValue;
    public String failureReason;
    /** Sanitised supporting evidence (masked PAN, sensitive keys removed). */
    public Map<String, Object> evidence;
    /** Reference to the rule's source (spec document/section/page, TT master version…). */
    public String ruleSource;
    public Instant detectedAt;
    public Status status = Status.OPEN;
    public String statusComment;
}
