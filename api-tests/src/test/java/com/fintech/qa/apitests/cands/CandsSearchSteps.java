package com.fintech.qa.apitests.cands;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.cucumber.datatable.DataTable;
import io.cucumber.java.Before;
import io.cucumber.java.Scenario;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import org.opentest4j.TestAbortedException;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Steps for cands_transaction_search.feature. Logs in to UAM once (token kept in memory, re-used until it is about
 * to expire), sends the token as "Authorization: Bearer …" to the C&S search API, fetches every page and aggregates.
 * Only counts and amounts are reported; customer fields in the response are never written anywhere.
 */
public class CandsSearchSteps {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String MISSING = "(missing)";
    private static String token;
    private static Instant tokenExpires = Instant.EPOCH;

    private Scenario scenario;
    private SearchReport.Run run;
    private final List<JsonNode> records = new ArrayList<>();
    private int totalCount = -1;

    @Before
    public void before(Scenario s) {
        this.scenario = s;
    }

    // ------------------------------------------------------------------------------------------------ login

    @Given("I am logged in to UAM")
    public void login() {
        if (token != null && Instant.now().isBefore(tokenExpires)) return;
        String user = System.getenv("UAM_USERNAME");
        String password = System.getenv("UAM_PASSWORD");
        if (blank(user) || blank(password)) {
            throw new TestAbortedException("NOT CONFIGURED: set UAM_USERNAME and UAM_PASSWORD");
        }
        Map<String, Object> body = Map.of("messageID", "/api/uam/auth/login",
                "requestObject", Map.of("identifier", user, "password", password));
        Response r = RestAssured.given().baseUri(env("UAM_BASE_URL", "https://ops-uam.testtoucanpay.in"))
                .contentType(ContentType.JSON).body(body).post("/api/uam/auth/login");
        assertEquals(200, r.statusCode(), "UAM login HTTP status");
        JsonNode j = read(r);
        assertTrue(j.path("success").asBoolean(), "UAM login success=true, message: " + j.path("message").asText());
        token = j.path("access_token").asText(null);
        assertTrue(!blank(token), "UAM login returned an access_token");
        long expiresIn = j.path("expires_in").asLong(300);
        tokenExpires = Instant.now().plusSeconds(Math.max(30, expiresIn - 60));
        scenario.log("UAM login OK – token valid for " + expiresIn + " s (not shown)");
    }

    // ------------------------------------------------------------------------------------------------ search

    @When("I search C&S transactions from {string} to {string} with status {string}")
    public void search(String from, String to, String status) {
        LocalDate.parse(from);
        LocalDate.parse(to);
        int pageSize = Integer.parseInt(env("CANDS_PAGE_SIZE", "100"));
        run = SearchReport.start(scenario.getName(), from, to, status, pageSize);
        records.clear();
        int page = 0;
        long started = System.currentTimeMillis();
        while (true) {
            Map<String, Object> req = new LinkedHashMap<>();
            req.put("requestType", "ALL");
            req.put("txnfromDate", from);
            req.put("txntoDate", to);
            req.put("txnStatus", status);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("messageID", "/api/cands/transaction/search");
            body.put("requestType", "LIST");
            body.put("requestObject", req);
            body.put("pageNo", page);
            body.put("pageSize", pageSize);
            Response r = RestAssured.given().baseUri(env("CANDS_BASE_URL", "https://ops-cands.testtoucanpay.in"))
                    .header("Authorization", "Bearer " + token)
                    .contentType(ContentType.JSON).body(body).post("/api/cands/transaction/search");
            run.requests++;
            assertEquals(200, r.statusCode(), "search page " + page + " HTTP status");
            JsonNode j = read(r);
            assertTrue(j.path("success").asBoolean(), "search page " + page + " success=true, message: " + j.path("message").asText());
            if (totalCount < 0) totalCount = j.path("totalCount").asInt(-1);
            JsonNode rows = j.path("responseObject");
            if (!rows.isArray() || rows.isEmpty()) break;
            rows.forEach(records::add);
            page++;
            if (records.size() >= totalCount || page >= 10_000) break;
        }
        run.totalCount = totalCount;
        run.fetched = records.size();
        run.pages = page;
        run.durationMs = System.currentTimeMillis() - started;
        scenario.log("Fetched " + records.size() + " of totalCount " + totalCount + " in " + page + " page(s), "
                + run.requests + " request(s), " + run.durationMs + " ms");
    }

    // ------------------------------------------------------------------------------------------------ checks

    @Then("all pages are fetched and the number of records equals totalCount")
    public void allFetched() {
        check("records fetched = totalCount", records.size() == totalCount,
                "fetched " + records.size() + ", totalCount " + totalCount);
    }

    @Then("every record is unique by {string}")
    public void unique(String field) {
        Set<String> seen = new HashSet<>();
        List<String> dup = new ArrayList<>();
        for (JsonNode n : records) if (!seen.add(value(n, field))) dup.add(value(n, field));
        check("unique by " + field, dup.isEmpty(), dup.size() + " duplicate(s)" + sample(dup));
    }

    @Then("every record has {string} between {string} and {string}")
    public void dateBetween(String field, String from, String to) {
        LocalDate f = LocalDate.parse(from);
        LocalDate t = LocalDate.parse(to);
        List<String> outside = new ArrayList<>();
        for (JsonNode n : records) {
            String v = value(n, field);
            try {
                LocalDate d = LocalDate.parse(v.substring(0, 10));
                if (d.isBefore(f) || d.isAfter(t)) outside.add(value(n, "id") + " " + v);
            } catch (RuntimeException e) {
                outside.add(value(n, "id") + " " + v);
            }
        }
        check(field + " within " + from + " … " + to, outside.isEmpty(), outside.size() + " outside the range" + sample(outside));
    }

    @Then("every record has {string} equal to {string}")
    public void fieldEquals(String field, String expected) {
        List<String> wrong = new ArrayList<>();
        for (JsonNode n : records) if (!expected.equals(value(n, field))) wrong.add(value(n, "id") + "=" + value(n, field));
        check(field + " = " + expected, wrong.isEmpty(), wrong.size() + " record(s) differ" + sample(wrong));
    }

    // ------------------------------------------------------------------------------------------------ counts

    @Then("I count the records per {string}")
    public void countPer(String field) {
        Map<String, SearchReport.Bucket> by = new TreeMap<>();
        for (JsonNode n : records) by.computeIfAbsent(value(n, field), k -> new SearchReport.Bucket()).add(n);
        addTable("Records per " + field, field, by);
    }

    @Then("I count the records per {string} and {string}")
    public void countPerTwo(String a, String b) {
        Map<String, SearchReport.Bucket> by = new TreeMap<>();
        for (JsonNode n : records) by.computeIfAbsent(value(n, a) + " / " + value(n, b), k -> new SearchReport.Bucket()).add(n);
        addTable("Records per " + a + " and " + b, a + " / " + b, by);
    }

    @Then("I group the records by {string}:")
    public void group(String field, DataTable table) {
        Map<String, String> codeToGroup = new LinkedHashMap<>();
        Map<String, SearchReport.Bucket> groups = new LinkedHashMap<>();
        for (Map<String, String> row : table.asMaps()) {
            String g = row.get("group").trim();
            groups.put(g, new SearchReport.Bucket());
            String values = row.get("values");
            if (values == null) continue;
            for (String v : values.split(",")) {
                if (v.isBlank()) continue;
                String prev = codeToGroup.put(v.trim(), g);
                if (prev != null) fail("schemeCode " + v.trim() + " is listed in two groups: " + prev + " and " + g);
            }
        }
        SearchReport.Bucket other = new SearchReport.Bucket();
        Map<String, Integer> ungroupedCodes = new TreeMap<>();
        for (JsonNode n : records) {
            String v = value(n, field);
            String g = codeToGroup.get(v);
            if (g == null) {
                other.add(n);
                ungroupedCodes.merge(v, 1, Integer::sum);
            } else {
                groups.get(g).add(n);
            }
        }
        for (Map<String, String> row : table.asMaps()) {
            if (blank(row.get("values"))) groups.get(row.get("group").trim()).note = "no " + field + " value configured";
        }
        if (other.count > 0) {
            other.note = "codes: " + ungroupedCodes;
            groups.put("Not grouped", other);
        }
        addTable("Records per scheme group (by " + field + ")", "group", groups);
        int sum = groups.values().stream().mapToInt(x -> x.count).sum();
        check("scheme groups add up to all records", sum == records.size(), sum + " vs " + records.size());
    }

    @Then("the count per {string} is:")
    public void expectedCounts(String field, DataTable table) {
        Map<String, Integer> actual = new TreeMap<>();
        for (JsonNode n : records) actual.merge(value(n, field), 1, Integer::sum);
        List<String> wrong = new ArrayList<>();
        for (Map<String, String> row : table.asMaps()) {
            int expected = Integer.parseInt(row.get("count").trim());
            int got = actual.getOrDefault(row.get("value").trim(), 0);
            if (got != expected) wrong.add(row.get("value") + ": expected " + expected + ", got " + got);
        }
        check("expected counts per " + field, wrong.isEmpty(), String.join("; ", wrong));
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private void addTable(String title, String keyLabel, Map<String, SearchReport.Bucket> rows) {
        run.tables.add(new SearchReport.Table(title, keyLabel, rows));
        StringBuilder sb = new StringBuilder(title).append('\n');
        rows.forEach((k, b) -> sb.append(String.format("  %-40s %6d   %s%s%n", k, b.count, b.amounts(),
                b.note == null ? "" : "   (" + b.note + ")")));
        sb.append(String.format("  %-40s %6d%n", "TOTAL", rows.values().stream().mapToInt(x -> x.count).sum()));
        scenario.log(sb.toString());
        System.out.print(sb);
    }

    private void check(String name, boolean ok, String detail) {
        run.checks.add(new SearchReport.Check(name, ok, ok ? null : detail));
        if (!ok) fail(name + ": " + detail);
    }

    /** Dotted path, e.g. "txnAmount.code". Missing or null values are counted as "(missing)", never dropped. */
    static String value(JsonNode n, String path) {
        JsonNode cur = n;
        for (String p : path.split("\\.")) cur = cur == null ? null : cur.get(p);
        return cur == null || cur.isNull() || cur.asText().isEmpty() ? MISSING : cur.asText();
    }

    static BigDecimal amount(JsonNode n) {
        JsonNode v = n.path("txnAmount").path("value");
        return v.isNumber() || v.isTextual() ? new BigDecimal(v.asText()) : null;
    }

    private static JsonNode read(Response r) {
        try {
            return JSON.readTree(r.asString());
        } catch (Exception e) {
            throw new AssertionError("Response is not JSON (HTTP " + r.statusCode() + ")");
        }
    }

    private static String sample(List<String> l) {
        return l.isEmpty() ? "" : " e.g. " + String.join(", ", l.subList(0, Math.min(5, l.size())));
    }

    private static String env(String name, String def) {
        String v = System.getenv(name);
        return blank(v) ? def : v.trim();
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
