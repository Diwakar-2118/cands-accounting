package com.fintech.qa.apitests;

import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DynamicContainer;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.function.Executable;
import org.opentest4j.TestAbortedException;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.InputStream;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Runs every scenario in api-scenarios.yml as a JUnit dynamic test, in file order (later scenarios may use values
 * extracted by earlier ones). Unconfigured environments and pending groups are SKIPPED with a reason, never passed.
 */
class ApiScenarioTest {

    private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{(env:|var:)?([A-Za-z0-9_]+)}");
    private static final Map<String, String> VARS = new ConcurrentHashMap<>();

    @TestFactory
    @SuppressWarnings("unchecked")
    List<DynamicNode> scenarios() throws Exception {
        Map<String, Object> root;
        try (InputStream in = getClass().getResourceAsStream("/" + System.getProperty("api.scenarios", "api-scenarios.yml"))) {
            root = new Yaml(new SafeConstructor(new LoaderOptions())).load(in);
        }
        Map<String, Map<String, Object>> envs = (Map<String, Map<String, Object>>) root.get("environments");
        List<DynamicNode> groups = new ArrayList<>();
        for (Map<String, Object> group : (List<Map<String, Object>>) root.get("groups")) {
            String groupName = (String) group.get("name");
            Map<String, Object> env = envs.get((String) group.get("environment"));
            String baseUrl = baseUrl(env);
            List<Map<String, Object>> scenarios = (List<Map<String, Object>>) group.getOrDefault("scenarios", List.of());
            List<DynamicNode> tests = new ArrayList<>();
            if (scenarios.isEmpty()) {
                String reason = "NOT CONFIGURED: " + group.getOrDefault("pendingReason", "no scenarios defined");
                tests.add(DynamicTest.dynamicTest(groupName + " – contract pending",
                        tracked(groupName, "contract pending", () -> Assumptions.abort(reason))));
            }
            for (Map<String, Object> s : scenarios) {
                tests.add(DynamicTest.dynamicTest((String) s.get("name"), tracked(groupName, (String) s.get("name"), () -> {
                    if (baseUrl == null) {
                        Assumptions.abort("NOT CONFIGURED: environment variable " + env.get("baseUrlEnv") + " is not set");
                    }
                    run(groupName, s, baseUrl, env);
                })));
            }
            groups.add(DynamicContainer.dynamicContainer(groupName, tests));
        }
        return groups;
    }

    /** Wraps a test so its outcome (passed / failed / skipped + reason) lands in the run report. */
    private static Executable tracked(String group, String name, Executable body) {
        return () -> {
            long start = System.currentTimeMillis();
            try {
                body.execute();
                RunReport.record(group, name, "PASSED", null, System.currentTimeMillis() - start);
            } catch (TestAbortedException e) {
                RunReport.record(group, name, "SKIPPED", e.getMessage(), System.currentTimeMillis() - start);
                throw e;
            } catch (Throwable t) {
                RunReport.record(group, name, "FAILED", t.getMessage(), System.currentTimeMillis() - start);
                throw t;
            }
        };
    }

    @AfterAll
    static void writeReport() throws Exception {
        RunReport.write(java.nio.file.Path.of(System.getProperty("api.report.dir", "target/api-report")));
    }

    private static String baseUrl(Map<String, Object> env) {
        String fromEnv = System.getenv(String.valueOf(env.get("baseUrlEnv")));
        if (fromEnv != null && !fromEnv.isBlank()) return fromEnv;
        return (String) env.get("defaultBaseUrl");
    }

    @SuppressWarnings("unchecked")
    private void run(String group, Map<String, Object> s, String baseUrl, Map<String, Object> env) throws Exception {
        RequestSpecification req = RestAssured.given().baseUri(baseUrl).filter(new MetricsFilter(group))
                .relaxedHTTPSValidation().accept(ContentType.ANY);
        String user = (String) s.get("user");
        if (user != null) {
            Map<String, Object> u = ((Map<String, Map<String, Object>>) env.get("users")).get(user);
            String name = firstNonBlank(System.getenv(String.valueOf(u.get("userEnv"))), (String) u.get("defaultUser"));
            String pass = firstNonBlank(System.getenv(String.valueOf(u.get("passwordEnv"))), (String) u.get("defaultPassword"));
            if (name == null || pass == null) {
                Assumptions.abort("NOT CONFIGURED: credentials for user '" + user + "' are not set");
            }
            req = req.auth().preemptive().basic(name, pass);
        }
        String bearer = (String) s.get("bearer");
        if (bearer != null) {
            String token = VARS.get(bearer);
            if (token == null) {
                Assumptions.abort("NOT CONFIGURED: no token in ${var:" + bearer + "} – the login scenario did not run or did not succeed");
            }
            req = req.header("Authorization", "Bearer " + token);
        }
        Map<String, Object> headers = (Map<String, Object>) s.get("headers");
        if (headers != null) {
            for (Map.Entry<String, Object> h : headers.entrySet()) req = req.header(h.getKey(), resolve(String.valueOf(h.getValue())));
        }
        if (s.get("body") != null) {
            req = req.contentType(ContentType.JSON).body(resolveDeep(s.get("body")));
        }
        String method = String.valueOf(s.getOrDefault("method", "GET"));
        String path = resolve(String.valueOf(s.get("path")));

        Response res = req.request(method, path);
        Map<String, Object> poll = (Map<String, Object>) s.get("pollUntil");
        if (poll != null) {
            long deadline = System.currentTimeMillis() + 1000L * ((Number) poll.getOrDefault("timeoutSeconds", 60)).longValue();
            long interval = ((Number) poll.getOrDefault("intervalMs", 1000)).longValue();
            while (Objects.equals(String.valueOf((Object) res.jsonPath().get((String) poll.get("jsonPath"))), String.valueOf(poll.get("notEquals")))) {
                if (System.currentTimeMillis() > deadline) fail("Polling timed out waiting for " + poll);
                Thread.sleep(interval);
                res = req.request(method, path);
            }
        }

        RunReport.assertion();
        assertEquals(((Number) s.get("expectStatus")).intValue(), res.statusCode(),
                () -> "HTTP status for " + method + " " + path);
        if (s.get("maxResponseTimeMs") != null) {
            RunReport.assertion();
            long limit = ((Number) s.get("maxResponseTimeMs")).longValue();
            assertTrue(res.time() <= limit, "Response time " + res.time() + "ms exceeds " + limit + "ms");
        }
        for (Map<String, Object> a : (List<Map<String, Object>>) s.getOrDefault("assert", List.of())) {
            RunReport.assertion();
            check(a, res);
        }
        Map<String, String> extract = (Map<String, String>) s.get("extract");
        if (extract != null) {
            Response finalRes = res;
            extract.forEach((var, jp) -> {
                Object v = finalRes.jsonPath().get(jp);
                assertNotNull(v, "Could not extract " + var + " from " + jp);
                VARS.put(var, String.valueOf(v));
            });
        }
    }

    @SuppressWarnings("unchecked")
    private static void check(Map<String, Object> a, Response res) {
        if (a.containsKey("header")) {
            String h = res.header((String) a.get("header"));
            assertNotNull(h, "Missing header " + a.get("header"));
            assertTrue(h.contains(resolve(String.valueOf(a.get("contains")))), "Header " + a.get("header") + "=" + h);
            return;
        }
        String jp = (String) a.get("jsonPath");
        Object actual = res.jsonPath().get(jp);
        if (a.containsKey("equals")) {
            Object exp = a.get("equals");
            String expected = exp instanceof String str ? resolve(str) : String.valueOf(exp);
            assertEquals(expected, String.valueOf(actual), "jsonPath " + jp);
        }
        if (Boolean.TRUE.equals(a.get("notNull"))) {
            assertNotNull(actual, "jsonPath " + jp + " is null");
        }
        if (a.containsKey("greaterThan")) {
            assertNotNull(actual, "jsonPath " + jp + " is null");
            assertTrue(Double.parseDouble(actual.toString()) > ((Number) a.get("greaterThan")).doubleValue(),
                    "jsonPath " + jp + "=" + actual + " not > " + a.get("greaterThan"));
        }
        if (a.containsKey("oneOf")) {
            List<Object> allowed = (List<Object>) a.get("oneOf");
            assertTrue(allowed.stream().map(String::valueOf).anyMatch(x -> x.equals(String.valueOf(actual))),
                    "jsonPath " + jp + "=" + actual + " not in " + allowed);
        }
        if (a.containsKey("contains")) {
            assertTrue(String.valueOf(actual).contains(resolve(String.valueOf(a.get("contains")))), "jsonPath " + jp + "=" + actual);
        }
    }

    static String resolve(String text) {
        Matcher m = PLACEHOLDER.matcher(text);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String kind = m.group(1);
            String key = m.group(2);
            String value;
            if ("env:".equals(kind)) value = System.getenv(key);
            else if ("var:".equals(kind)) value = VARS.get(key);
            else if ("businessDate".equals(key)) value = firstNonBlank(System.getenv("BUSINESS_DATE"),
                    LocalDate.now(ZoneOffset.UTC).minusDays(1).toString());
            else if ("uuid".equals(key)) value = UUID.randomUUID().toString();
            else value = null;
            if (value == null) {
                Assumptions.abort("Placeholder ${" + (kind == null ? "" : kind) + key + "} has no value (earlier step failed or not configured)");
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(value));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    private static Object resolveDeep(Object o) {
        if (o instanceof String s) return resolve(s);
        if (o instanceof Map<?, ?> m) {
            Map<String, Object> out = new java.util.LinkedHashMap<>();
            ((Map<String, Object>) m).forEach((k, v) -> out.put(k, resolveDeep(v)));
            return out;
        }
        if (o instanceof List<?> l) return l.stream().map(ApiScenarioTest::resolveDeep).toList();
        return o;
    }

    private static String firstNonBlank(String a, String b) {
        return a != null && !a.isBlank() ? a : b;
    }
}
