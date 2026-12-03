package com.fintech.qa.csa.exception;

import com.fintech.qa.csa.core.Severity;
import com.fintech.qa.csa.execution.ModuleName;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.aggregation.Aggregation;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

@Service
public class ExceptionService {

    private final MongoTemplate app;

    public ExceptionService(MongoTemplate app) {
        this.app = app;
    }

    public record Filter(String executionId, ModuleName module, Severity severity, ExceptionRecord.Status status,
                         String processor, String paymentMethod, String transactionId, String ruleId,
                         LocalDate fromDate, LocalDate toDate) {
    }

    public Query query(Filter f) {
        List<Criteria> c = new ArrayList<>();
        if (f.executionId() != null) c.add(Criteria.where("executionId").is(f.executionId()));
        if (f.module() != null) c.add(Criteria.where("module").is(f.module()));
        if (f.severity() != null) c.add(Criteria.where("severity").is(f.severity()));
        if (f.status() != null) c.add(Criteria.where("status").is(f.status()));
        if (f.processor() != null) c.add(Criteria.where("processor").is(f.processor()));
        if (f.paymentMethod() != null) c.add(Criteria.where("paymentMethod").is(f.paymentMethod()));
        if (f.transactionId() != null) c.add(Criteria.where("transactionId").is(f.transactionId()));
        if (f.ruleId() != null) c.add(Criteria.where("ruleId").is(f.ruleId()));
        if (f.fromDate() != null) c.add(Criteria.where("businessDate").gte(f.fromDate()));
        if (f.toDate() != null) c.add(Criteria.where("businessDate").lte(f.toDate()));
        Query q = c.isEmpty() ? new Query() : new Query(new Criteria().andOperator(c.toArray(new Criteria[0])));
        return q.with(Sort.by(Sort.Direction.DESC, "detectedAt"));
    }

    public Map<String, Object> page(Filter f, int page, int size) {
        Query q = query(f);
        long total = app.count(q, ExceptionRecord.class);
        List<ExceptionRecord> items = app.find(q.skip((long) page * size).limit(size), ExceptionRecord.class);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", total);
        out.put("page", page);
        out.put("size", size);
        out.put("items", items);
        return out;
    }

    public List<ExceptionRecord> all(Filter f, int max) {
        return app.find(query(f).limit(max), ExceptionRecord.class);
    }

    /** Counts per field value (module, severity, processor, ruleId) for an execution. */
    public Map<String, Long> countBy(String executionId, String field) {
        Aggregation agg = Aggregation.newAggregation(
                Aggregation.match(Criteria.where("executionId").is(executionId)),
                Aggregation.group(field).count().as("n"));
        Map<String, Long> out = new LinkedHashMap<>();
        app.aggregate(agg, ExceptionRecord.class, org.bson.Document.class).getMappedResults()
                .forEach(d -> out.put(String.valueOf(d.get("_id")), ((Number) d.get("n")).longValue()));
        return out;
    }

    public ExceptionRecord updateStatus(String id, ExceptionRecord.Status status, String comment) {
        app.updateFirst(new Query(Criteria.where("_id").is(id)),
                new Update().set("status", status).set("statusComment", comment), ExceptionRecord.class);
        return app.findById(id, ExceptionRecord.class);
    }

    // ------------------------------------------------------------------------------------------- export

    private static final Map<String, Function<ExceptionRecord, Object>> COLUMNS = new LinkedHashMap<>();

    static {
        COLUMNS.put("Exception ID", e -> e.id);
        COLUMNS.put("Execution ID", e -> e.executionId);
        COLUMNS.put("Business Date", e -> e.businessDate);
        COLUMNS.put("Module", e -> e.module);
        COLUMNS.put("Validation Rule", e -> e.ruleId);
        COLUMNS.put("Severity", e -> e.severity);
        COLUMNS.put("Status", e -> e.status);
        COLUMNS.put("Transaction ID", e -> e.transactionId);
        COLUMNS.put("RRN", e -> e.rrn);
        COLUMNS.put("ARN", e -> e.arn);
        COLUMNS.put("Processor", e -> e.processor);
        COLUMNS.put("Payment Method", e -> e.paymentMethod);
        COLUMNS.put("Collection", e -> e.collection);
        COLUMNS.put("Document ID", e -> e.documentId);
        COLUMNS.put("Field", e -> e.field);
        COLUMNS.put("Expected Value", e -> e.expectedValue);
        COLUMNS.put("Actual Value", e -> e.actualValue);
        COLUMNS.put("Failure Reason", e -> e.failureReason);
        COLUMNS.put("Rule Source", e -> e.ruleSource);
        COLUMNS.put("Detected At (IST)", e -> e.detectedAt == null ? null
                : java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").format(e.detectedAt.atZone(java.time.ZoneId.of("Asia/Kolkata"))));
    }

    public byte[] csv(List<ExceptionRecord> rows) {
        StringBuilder sb = new StringBuilder();
        sb.append(String.join(",", COLUMNS.keySet())).append("\r\n");
        for (ExceptionRecord r : rows) {
            List<String> cells = new ArrayList<>();
            COLUMNS.values().forEach(fn -> cells.add(csvCell(fn.apply(r))));
            sb.append(String.join(",", cells)).append("\r\n");
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    static String csvCell(Object v) {
        if (v == null) return "";
        String s = v.toString();
        // Neutralise spreadsheet formula injection.
        if (!s.isEmpty() && "=+-@".indexOf(s.charAt(0)) >= 0) s = "'" + s;
        if (s.contains(",") || s.contains("\"") || s.contains("\n") || s.contains("\r")) {
            s = "\"" + s.replace("\"", "\"\"") + "\"";
        }
        return s;
    }

    public byte[] xlsx(List<ExceptionRecord> rows) throws IOException {
        try (SXSSFWorkbook wb = new SXSSFWorkbook(200); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("Exceptions");
            Row header = sheet.createRow(0);
            int c = 0;
            for (String h : COLUMNS.keySet()) header.createCell(c++).setCellValue(h);
            int r = 1;
            for (ExceptionRecord e : rows) {
                Row row = sheet.createRow(r++);
                int i = 0;
                for (Function<ExceptionRecord, Object> fn : COLUMNS.values()) {
                    Cell cell = row.createCell(i++);
                    Object v = fn.apply(e);
                    cell.setCellValue(v == null ? "" : v.toString());
                }
            }
            wb.write(out);
            wb.dispose();
            return out.toByteArray();
        }
    }
}
