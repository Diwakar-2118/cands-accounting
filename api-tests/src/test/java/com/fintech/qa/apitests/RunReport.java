package com.fintech.qa.apitests;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Collects scenario outcomes and request metrics, then writes target/api-report/summary.json and a self-contained
 * index.html in the style of a Newman run summary (requests, assertions, failures, skips, timings).
 * A run with skipped scenarios is reported as INCOMPLETE, never as a clean pass.
 */
final class RunReport {

    record Scenario(String group, String name, String outcome, String message, long durationMs) {
    }

    record Request(String group, String method, String path, int status, long ms, int bytes) {
    }

    private static final List<Scenario> SCENARIOS = new ArrayList<>();
    private static final List<Request> REQUESTS = new ArrayList<>();
    private static final AtomicInteger ASSERTIONS = new AtomicInteger();
    private static final Instant STARTED = Instant.now();

    private RunReport() {
    }

    static void assertion() {
        ASSERTIONS.incrementAndGet();
    }

    static synchronized void record(String group, String name, String outcome, String message, long durationMs) {
        SCENARIOS.add(new Scenario(group, name, outcome, redact(message), durationMs));
    }

    /** Tokens (JWTs) and password values must never reach the report, even inside an assertion message. */
    static String redact(String message) {
        if (message == null) return null;
        String out = message.replaceAll("eyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]*", "[REDACTED-TOKEN]");
        for (String env : new String[] {"UAM_PASSWORD", "PLATFORM_ANALYST_PASSWORD", "PLATFORM_VIEWER_PASSWORD", "PAYMENTS_API_PASSWORD"}) {
            String secret = System.getenv(env);
            if (secret != null && !secret.isBlank()) out = out.replace(secret, "[REDACTED]");
        }
        return out;
    }

    static synchronized void request(String group, String method, String path, int status, long ms, int bytes) {
        REQUESTS.add(new Request(group, method, path, status, ms, bytes));
    }

    static synchronized Map<String, Object> summary() {
        long failed = SCENARIOS.stream().filter(s -> s.outcome().equals("FAILED")).count();
        long skipped = SCENARIOS.stream().filter(s -> s.outcome().equals("SKIPPED")).count();
        long passed = SCENARIOS.stream().filter(s -> s.outcome().equals("PASSED")).count();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("startedAt", STARTED.toString());
        m.put("finishedAt", Instant.now().toString());
        m.put("scenarios", SCENARIOS.size());
        m.put("passed", passed);
        m.put("failed", failed);
        m.put("skipped", skipped);
        m.put("totalRequests", REQUESTS.size());
        m.put("totalAssertions", ASSERTIONS.get());
        m.put("failedAssertions", failed); // a failed scenario stops at its first failing assertion
        m.put("averageResponseMs", REQUESTS.isEmpty() ? null
                : Math.round(REQUESTS.stream().mapToLong(Request::ms).average().orElse(0)));
        m.put("minResponseMs", REQUESTS.isEmpty() ? null : REQUESTS.stream().mapToLong(Request::ms).min().getAsLong());
        m.put("maxResponseMs", REQUESTS.isEmpty() ? null : REQUESTS.stream().mapToLong(Request::ms).max().getAsLong());
        m.put("totalDataBytes", REQUESTS.stream().mapToLong(Request::bytes).sum());
        m.put("verdict", failed > 0 ? "FAILED" : skipped > 0 ? "INCOMPLETE" : "PASSED");
        m.put("scenarioResults", new ArrayList<>(SCENARIOS));
        m.put("requests", new ArrayList<>(REQUESTS));
        return m;
    }

    static void write(Path dir) throws Exception {
        Map<String, Object> s = summary();
        Files.createDirectories(dir);
        new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT).writeValue(dir.resolve("summary.json").toFile(), s);
        Files.writeString(dir.resolve("index.html"), html(s), StandardCharsets.UTF_8);
        System.out.println("API report: " + dir.toAbsolutePath().resolve("index.html") + " verdict=" + s.get("verdict"));
    }

    private static String esc(Object o) {
        if (o == null) return "—";
        return o.toString().replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    private static String tile(String label, Object value, boolean alert) {
        return "<div class='tile" + (alert ? " alert" : "") + "'><div class='label'>" + esc(label)
                + "</div><div class='value'>" + esc(value) + "</div></div>";
    }

    @SuppressWarnings("unchecked")
    private static String html(Map<String, Object> s) {
        StringBuilder rows = new StringBuilder();
        for (Scenario sc : (List<Scenario>) s.get("scenarioResults")) {
            String icon = switch (sc.outcome()) {
                case "PASSED" -> "&#10003; ";
                case "FAILED" -> "&#10005; ";
                default -> "&#8856; ";
            };
            rows.append("<tr><td>").append(esc(sc.group())).append("</td><td>").append(esc(sc.name()))
                    .append("</td><td><span class='pill ").append(sc.outcome().toLowerCase()).append("'>")
                    .append(icon).append(sc.outcome()).append("</span></td><td>").append(sc.durationMs())
                    .append(" ms</td><td class='msg'>").append(esc(sc.message())).append("</td></tr>\n");
        }
        StringBuilder reqs = new StringBuilder();
        for (Request r : (List<Request>) s.get("requests")) {
            reqs.append("<tr><td>").append(esc(r.group())).append("</td><td>").append(esc(r.method()))
                    .append("</td><td class='mono'>").append(esc(r.path())).append("</td><td>").append(r.status())
                    .append("</td><td>").append(r.ms()).append(" ms</td><td>").append(r.bytes()).append("</td></tr>\n");
        }
        long failed = (Long) s.get("failed");
        long skipped = (Long) s.get("skipped");
        String tiles = tile("Total requests", s.get("totalRequests"), false)
                + tile("Total assertions", s.get("totalAssertions"), false)
                + tile("Passed tests", s.get("passed"), false)
                + tile("Failed tests", failed, failed > 0)
                + tile("Skipped tests", skipped, skipped > 0)
                + tile("Avg response", s.get("averageResponseMs") == null ? null : s.get("averageResponseMs") + " ms", false)
                + tile("Min / max response", s.get("minResponseMs") == null ? null
                        : s.get("minResponseMs") + " / " + s.get("maxResponseMs") + " ms", false)
                + tile("Data received", s.get("totalDataBytes") + " B", false);
        String css = "body{font-family:Segoe UI,Arial,sans-serif;margin:0;background:#fff;color:#1f2328}"
                + "header{border-bottom:3px solid #f26b1d;padding:16px 28px}h1{margin:0;font-size:20px}h1 span{color:#f26b1d}"
                + ".sub{color:#59636e;font-size:13px;margin-top:4px}main{padding:20px 28px}"
                + ".tiles{display:grid;grid-template-columns:repeat(auto-fill,minmax(170px,1fr));gap:12px}"
                + ".tile{border:1px solid #e5e7eb;border-radius:8px;padding:14px}.tile.alert{border-color:#f26b1d;background:#fff6f0}"
                + ".label{font-size:12px;color:#59636e;text-transform:uppercase;letter-spacing:.04em}"
                + ".value{font-size:26px;font-weight:600;margin-top:6px}"
                + "table{width:100%;border-collapse:collapse;margin-top:12px;font-size:13px}"
                + "th{text-align:left;background:#fafafa;border-bottom:2px solid #f26b1d;padding:8px}"
                + "td{border-bottom:1px solid #eee;padding:7px 8px;vertical-align:top}.mono{font-family:Consolas,monospace}"
                + ".msg{color:#59636e;max-width:520px}.pill{padding:2px 8px;border-radius:10px;font-size:12px;font-weight:600}"
                + ".passed{background:#e8f5ee;color:#1a7f4b}.failed{background:#fde8e8;color:#b42318}"
                + ".skipped{background:#f2f2f2;color:#59636e}h2{font-size:16px;margin-top:28px}.verdict{font-weight:700;color:#f26b1d}";
        return "<!DOCTYPE html><html lang='en'><head><meta charset='utf-8'><title>API Automation Run</title><style>" + css
                + "</style></head><body><header><h1>API Automation <span>Run Summary</span></h1><div class='sub'>Java + Rest Assured"
                + " &middot; started " + esc(s.get("startedAt")) + " &middot; finished " + esc(s.get("finishedAt"))
                + " &middot; verdict <span class='verdict'>" + esc(s.get("verdict")) + "</span></div></header><main>"
                + "<div class='tiles'>" + tiles + "</div>"
                + "<h2>Scenarios</h2><table><tr><th>Group</th><th>Scenario</th><th>Result</th><th>Duration</th>"
                + "<th>Detail / skip reason</th></tr>" + rows + "</table>"
                + "<h2>Requests</h2><table><tr><th>Group</th><th>Method</th><th>Path</th><th>Status</th><th>Time</th>"
                + "<th>Bytes</th></tr>" + reqs + "</table></main></body></html>";
    }
}
