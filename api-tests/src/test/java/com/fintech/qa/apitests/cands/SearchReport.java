package com.fintech.qa.apitests.cands;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.PropertyAccessor;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import io.cucumber.java.AfterAll;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Collects the counts of every search scenario and writes target/cands-report/summary.json and index.html.
 * Contains only counts, amounts and check results – no customer or card data.
 */
public final class SearchReport {

    public static final class Bucket {
        public int count;
        public final Map<String, BigDecimal> amountByCurrency = new TreeMap<>();
        public String note;

        void add(JsonNode n) {
            count++;
            BigDecimal a = CandsSearchSteps.amount(n);
            if (a != null) amountByCurrency.merge(CandsSearchSteps.value(n, "txnAmount.code"), a, BigDecimal::add);
        }

        String amounts() {
            List<String> parts = new ArrayList<>();
            amountByCurrency.forEach((c, v) -> parts.add(c + " " + v.setScale(2, RoundingMode.HALF_UP).toPlainString()));
            return String.join(" · ", parts);
        }
    }

    public record Table(String title, String keyLabel, Map<String, Bucket> rows) {
    }

    public record Check(String name, boolean passed, String detail) {
    }

    public static final class Run {
        public final String scenario;
        public final String from;
        public final String to;
        public final String status;
        public final int pageSize;
        public int totalCount;
        public int fetched;
        public int pages;
        public int requests;
        public long durationMs;
        public final List<Check> checks = new ArrayList<>();
        public final List<Table> tables = new ArrayList<>();

        Run(String scenario, String from, String to, String status, int pageSize) {
            this.scenario = scenario;
            this.from = from;
            this.to = to;
            this.status = status;
            this.pageSize = pageSize;
        }
    }

    private static final List<Run> RUNS = new ArrayList<>();

    private SearchReport() {
    }

    static synchronized Run start(String scenario, String from, String to, String status, int pageSize) {
        Run r = new Run(scenario, from, to, status, pageSize);
        RUNS.add(r);
        return r;
    }

    @AfterAll
    public static void write() throws Exception {
        if (RUNS.isEmpty()) return;
        Path dir = Path.of(System.getProperty("cands.report.dir", "target/cands-report"));
        Files.createDirectories(dir);
        String generated = ZonedDateTime.now(ZoneId.of("Asia/Kolkata")).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'IST'"));
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("generatedAt", generated);
        json.put("runs", RUNS);
        new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT)
                .setVisibility(PropertyAccessor.FIELD, JsonAutoDetect.Visibility.ANY)
                .writeValue(dir.resolve("summary.json").toFile(), json);
        Files.writeString(dir.resolve("index.html"), html(generated), StandardCharsets.UTF_8);
        System.out.println("C&S search report: " + dir.toAbsolutePath().resolve("index.html"));
    }

    private static String html(String generated) {
        StringBuilder h = new StringBuilder("<!doctype html><html><head><meta charset=\"utf-8\"><title>C&amp;S transaction search report</title><style>"
                + "body{font:14px 'Segoe UI',system-ui,sans-serif;color:#1f2328;margin:24px;max-width:1100px}"
                + "h1{border-bottom:3px solid #f26b1d;padding-bottom:6px;font-size:22px}h2{margin-top:28px;font-size:18px}h3{margin:18px 0 6px;font-size:14px}"
                + "table{border-collapse:collapse;margin:4px 0 10px}td,th{border:1px solid #e6e8eb;padding:4px 10px;text-align:left}"
                + "th{background:#fafbfc}.num{text-align:right;font-variant-numeric:tabular-nums}.ok{color:#1a7f4b}.bad{color:#b42318}"
                + ".muted{color:#59636e;font-size:12px}tr.total td{font-weight:600;background:#fff4ec}"
                + "</style></head><body><h1>C&amp;S transaction search – records per platform type and scheme</h1>");
        h.append("<p class=muted>Generated ").append(generated).append(" · only counts and amounts are shown; no customer or card data.</p>");
        for (Run r : RUNS) {
            boolean ok = r.checks.stream().allMatch(Check::passed);
            h.append("<h2>").append(esc(r.scenario)).append(" <span class=").append(ok ? "ok>✓ passed" : "bad>✕ failed").append("</span></h2>");
            h.append("<p>Dates <b>").append(r.from).append(" → ").append(r.to).append("</b> · status <b>").append(esc(r.status))
                    .append("</b> · totalCount <b>").append(r.totalCount).append("</b> · fetched <b>").append(r.fetched)
                    .append("</b> in ").append(r.pages).append(" page(s) of ").append(r.pageSize).append(" · ")
                    .append(r.requests).append(" request(s) · ").append(r.durationMs).append(" ms</p>");
            h.append("<table><tr><th>Check</th><th>Result</th></tr>");
            for (Check c : r.checks) {
                h.append("<tr><td>").append(esc(c.name())).append("</td><td class=")
                        .append(c.passed() ? "ok>✓ pass" : "bad>✕ " + esc(c.detail())).append("</td></tr>");
            }
            h.append("</table>");
            for (Table t : r.tables) {
                h.append("<h3>").append(esc(t.title())).append("</h3><table><tr><th>").append(esc(t.keyLabel()))
                        .append("</th><th class=num>Records</th><th class=num>Amount</th><th>Note</th></tr>");
                int total = 0;
                for (Map.Entry<String, Bucket> e : t.rows().entrySet()) {
                    Bucket b = e.getValue();
                    total += b.count;
                    h.append("<tr><td>").append(esc(e.getKey())).append("</td><td class=num>").append(b.count)
                            .append("</td><td class=num>").append(esc(b.amounts())).append("</td><td class=muted>")
                            .append(b.note == null ? "" : esc(b.note)).append("</td></tr>");
                }
                h.append("<tr class=total><td>Total</td><td class=num>").append(total).append("</td><td></td><td></td></tr></table>");
            }
        }
        return h.append("</body></html>").toString();
    }

    private static String esc(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
