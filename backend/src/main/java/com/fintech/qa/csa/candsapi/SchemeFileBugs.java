package com.fintech.qa.csa.candsapi;

import com.fintech.qa.csa.core.Severity;
import com.fintech.qa.csa.exception.ExceptionRecord;
import com.fintech.qa.csa.execution.ModuleName;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Raises the defects of the daily outgoing scheme-file check as bugs on the Exceptions page (the platform's own
 * "exceptions" collection; nothing is written to C&S or accounting). One bug per environment, generation day, planned
 * file and rule, so re-checks do not duplicate it. A bug that no longer shows is closed as resolved with a note, and
 * re-opened if it shows again; one marked false positive or acknowledged is left as the user set it.
 */
@Service
public class SchemeFileBugs {

    private static final Logger log = LoggerFactory.getLogger(SchemeFileBugs.class);
    static final String EXECUTION = "scheme-files-check";
    static final String AUTO_CLEARED = "Cleared by the scheme file re-check";

    private final MongoTemplate app;

    public SchemeFileBugs(MongoTemplate app) {
        this.app = app;
    }

    static String id(String env, String date, String itemId, String rule) {
        return "SF-" + env + "-" + date + "-" + itemId + "-" + rule;
    }

    /** Records the defects in a READY check result and adds each day item's bug (id, rule, status) to it. */
    @SuppressWarnings("unchecked")
    public void record(String env, Map<String, Object> result) {
        List<Map<String, Object>> days = (List<Map<String, Object>>) result.get("days");
        if (days == null) return;
        long open = 0;
        for (Map<String, Object> day : days) {
            String date = String.valueOf(day.get("date"));
            for (Map<String, Object> item : (List<Map<String, Object>>) day.get("items")) {
                String itemId = String.valueOf(item.get("id"));
                Map<String, Object> d = (Map<String, Object>) item.get("defect");
                String keep = d == null ? null : id(env, date, itemId, String.valueOf(d.get("rule")));
                resolveOthers(env, date, itemId, keep);
                if (d == null) continue;
                ExceptionRecord e = raise(env, LocalDate.parse(date), item, d, keep);
                Map<String, Object> bug = new LinkedHashMap<>();
                bug.put("id", e.id);
                bug.put("rule", e.ruleId);
                bug.put("status", e.status);
                item.put("bug", bug);
                if (e.status == ExceptionRecord.Status.OPEN) open++;
            }
        }
        @SuppressWarnings("unchecked") Map<String, Object> summary = (Map<String, Object>) result.get("summary");
        if (summary != null) summary.put("bugs", open);
    }

    private ExceptionRecord raise(String env, LocalDate date, Map<String, Object> item, Map<String, Object> d, String id) {
        ExceptionRecord e = app.findById(id, ExceptionRecord.class);
        if (e != null) {
            if (e.status == ExceptionRecord.Status.RESOLVED) {
                app.updateFirst(new Query(Criteria.where("_id").is(id)), new Update().set("status", ExceptionRecord.Status.OPEN)
                        .set("statusComment", "Seen again by the scheme file check").set("detectedAt", Instant.now()), ExceptionRecord.class);
                e.status = ExceptionRecord.Status.OPEN;
            }
            return e;
        }
        e = new ExceptionRecord();
        e.id = id;
        e.executionId = EXECUTION;
        e.businessDate = date;
        e.module = ModuleName.OUTGOING_FILES;
        e.ruleId = String.valueOf(d.get("rule"));
        e.severity = Severity.HIGH;
        e.processor = env;
        e.category = String.valueOf(item.get("name"));
        e.collection = "C&S /api/clearing/getallfiles";
        e.field = str(d.get("field"));
        e.expectedValue = str(d.get("expected"));
        e.actualValue = str(d.get("actual"));
        e.failureReason = str(d.get("reason"));
        Map<String, Object> ev = new LinkedHashMap<>();
        ev.put("environment", env);
        ev.put("generationDate", date.toString());
        ev.put("plannedFile", item.get("name"));
        ev.put("files", d.get("files"));
        ev.put("salesDay", d.get("salesDay"));
        ev.put("eligibleSales", d.get("transactions"));
        e.evidence = ev;
        e.ruleSource = "cands/scheme-files.yml daily plan; C&S transactions of the day before (PRESENTMENT; SUCCESS or AUTHORIZED) per file group";
        e.detectedAt = Instant.now();
        app.insert(e);
        log.info("Scheme file bug raised: {}", id);
        return e;
    }

    /** Closes open bugs of this day and planned file other than {@code keep}: they no longer show. */
    private void resolveOthers(String env, String date, String itemId, String keep) {
        Criteria c = Criteria.where("_id").regex("^" + Pattern.quote(id(env, date, itemId, "")))
                .and("status").is(ExceptionRecord.Status.OPEN);
        if (keep != null) c = c.andOperator(Criteria.where("_id").ne(keep));
        app.updateMulti(new Query(c), new Update().set("status", ExceptionRecord.Status.RESOLVED)
                .set("statusComment", AUTO_CLEARED), ExceptionRecord.class);
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }
}
