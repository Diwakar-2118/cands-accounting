package com.fintech.qa.csa.candsapi;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fintech.qa.csa.configuration.EnvironmentService;
import com.fintech.qa.csa.configuration.EnvironmentService.ApiSettings;
import com.fintech.qa.csa.configuration.EnvironmentService.SchemeGroup;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import jakarta.annotation.PreDestroy;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Platform and scheme counts straight from the C&S application: UAM login (POST /api/uam/auth/login), then the
 * access_token as "Authorization: Bearer" on POST /api/cands/transaction/search for every page of the requested dates,
 * for every txnStatus. Read-only. Only aggregates (counts and amounts) are kept – customer, card and
 * contact fields of the response are never stored, logged or returned. Results are cached per environment and date
 * range; a fetch runs in the background because the search can take tens of seconds.
 */
@Service
public class CandsApiService {

    private static final Logger log = LoggerFactory.getLogger(CandsApiService.class);
    static final java.time.ZoneId IST = java.time.ZoneId.of("Asia/Kolkata");
    /** Ranges that include today are re-fetched after this many seconds, so the dashboard follows live traffic. */
    static final int LIVE_TTL_SECONDS = 60;
    private static final int PAGE_SIZE = 100;
    private static final ObjectMapper JSON = new ObjectMapper();

    private final EnvironmentService environments;
    private final AccountingLookup accounting;
    /**
     * Apache HttpClient tries every address a host name resolves to: the C&S / UAM names point at several servers and
     * one of them is not reachable from every network (the JDK client only ever tries the first address).
     */
    private final org.apache.hc.client5.http.impl.classic.CloseableHttpClient http =
            org.apache.hc.client5.http.impl.classic.HttpClients.custom()
                    .setConnectionManager(org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder.create()
                            .setDefaultConnectionConfig(org.apache.hc.client5.http.config.ConnectionConfig.custom()
                                    .setConnectTimeout(org.apache.hc.core5.util.Timeout.ofSeconds(8))
                                    .setSocketTimeout(org.apache.hc.core5.util.Timeout.ofSeconds(120)).build())
                            .build())
                    .disableCookieManagement()
                    .build();
    private final ExecutorService pool = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "cands-api");
        t.setDaemon(true);
        return t;
    });
    private final Map<String, Job> jobs = new ConcurrentHashMap<>();
    private final Map<String, Token> tokens = new ConcurrentHashMap<>();
    /** Accounting lookups per date range: entries found per RRN, RRNs checked, and when it was last searched. */
    private final Map<String, AccountingCache> accountingCache = new ConcurrentHashMap<>();
    /** Accounting is searched again at most this often (the search scans the accounting entry collections). */
    static final int ACCOUNTING_RECHECK_SECONDS = 180;
    /** The archive collections (_arch) are only searched for dates older than this. */
    static final int ARCHIVE_AFTER_DAYS = 30;

    private static final class AccountingCache {
        final Map<String, List<AccountingLookup.Entry>> found = new ConcurrentHashMap<>();
        final Set<String> checked = ConcurrentHashMap.newKeySet();
        volatile Instant at = Instant.EPOCH;
        volatile Map<String, Object> last = Map.of();
    }

    public CandsApiService(EnvironmentService environments, AccountingLookup accounting) {
        this.environments = environments;
        this.accounting = accounting;
    }

    private record Token(String value, Instant expires) {
    }

    private static final class Job {
        volatile String state = "LOADING";
        volatile Map<String, Object> result;
        volatile List<JsonNode> rows = List.of();
        volatile String error;
        volatile Instant finishedAt;
        final Instant startedAt = Instant.now();
    }

    @PreDestroy
    void stop() throws java.io.IOException {
        pool.shutdownNow();
        http.close();
    }

    /** Returns the cached summary, starting (or restarting when stale / refresh=true) the fetch in the background. */
    public Map<String, Object> summary(LocalDate from, LocalDate to, boolean refresh) {
        ApiSettings s = environments.apiSettings();
        Map<String, Object> out = new LinkedHashMap<>();
        if (s == null || !s.configured()) {
            out.put("state", "NOT_CONFIGURED");
            out.put("message", s == null ? "No environment is active"
                    : "Enter the C&S API settings (UAM URL, C&S URL, user, password) for " + s.code() + " on the Configuration page");
            return out;
        }
        if (to.isBefore(from)) throw new IllegalArgumentException("'to' is before 'from'");
        if (from.plusDays(31).isBefore(to)) throw new IllegalArgumentException("At most 31 days per request");
        String key = s.code() + "|" + from + "|" + to + "|" + s.schemeGroups();
        Job job = jobs.get(key);
        boolean live = !to.isBefore(LocalDate.now(IST));
        long ttl = live ? LIVE_TTL_SECONDS : s.cacheMinutes() * 60L;
        boolean stale = job != null && job.finishedAt != null && job.finishedAt.plusSeconds(ttl).isBefore(Instant.now());
        if (job == null || refresh && !"LOADING".equals(job.state) || stale) {
            Job fresh = new Job();
            if (job != null && job.result != null) {
                fresh.result = job.result;
                fresh.rows = job.rows;
            }   // keep showing the previous numbers
            jobs.put(key, fresh);
            pool.submit(() -> run(fresh, s, from, to));
            job = fresh;
        }
        out.put("state", job.state);
        out.put("live", live);
        out.put("environment", s.code());
        out.put("error", job.error);
        out.put("startedAt", job.startedAt);
        out.put("finishedAt", job.finishedAt);
        out.put("result", job.result);
        return out;
    }

    /** C&S transactions of the dates keyed by RRN, from the same background fetch; null until that fetch is ready. */
    public Map<String, JsonNode> byRrn(LocalDate from, LocalDate to) {
        Map<String, Object> out = summary(from, to, false);
        ApiSettings s = environments.apiSettings();
        if (out.get("result") == null || s == null) return null;
        Job job = jobs.get(s.code() + "|" + from + "|" + to + "|" + s.schemeGroups());
        if (job == null || job.rows == null) return null;
        Map<String, JsonNode> m = new HashMap<>();
        for (JsonNode n : job.rows) {
            String rrn = text(n, "rrn");
            if (!rrn.isBlank()) m.putIfAbsent(rrn, n);
        }
        return m;
    }

    /**
     * The fetched transactions for the dates, filtered (platform type, scheme code, scheme group, status, free text)
     * and paged. Uses the same background fetch as {@link #summary}; state LOADING until it is ready.
     */
    public Map<String, Object> transactions(LocalDate from, LocalDate to, String platform, String scheme, String group,
                                            String status, String q, String inAccounting, int page, int size) {
        return transactions(from, to, platform, scheme, group, status, q, inAccounting, Map.of(), page, size);
    }

    /** Fields the "Filter by" panel may match on, all from {@link #LIST_FIELDS} (text contains, case ignored). */
    static final List<String> FILTER_FIELDS = List.of("rrn", "arn", "invoiceNumber", "merchantNumber", "terminalNumber",
            "merchantName", "transactionCode", "runNumber", "inputSourceId", "utr");
    /** Fields the "Filter by" panel matches exactly (dropdowns). */
    static final List<String> EXACT_FIELDS = List.of("paymentMode", "settlementStatus", "lifeCycleStatus",
            "paymentReleaseStatusEnum", "dbOrcrToMerchant", "paymentReleaseDate");

    public Map<String, Object> transactions(LocalDate from, LocalDate to, String platform, String scheme, String group,
                                            String status, String q, String inAccounting, Map<String, String> fields,
                                            int page, int size) {
        Map<String, Object> out = summary(from, to, false);
        Object result = out.remove("result");
        ApiSettings s = environments.apiSettings();
        if (result == null || s == null) {
            out.put("rows", List.of());
            out.put("total", 0);
            return out;
        }
        Job job = jobs.get(s.code() + "|" + from + "|" + to + "|" + s.schemeGroups());
        List<JsonNode> all = job == null ? List.of() : job.rows;
        Set<String> groupCodes = null;
        if (group != null && !group.isBlank()) {
            groupCodes = new HashSet<>();
            Set<String> grouped = new HashSet<>();
            for (SchemeGroup g : s.schemeGroups()) {
                if (g.values() == null) continue;
                for (String v : g.values().split(",")) {
                    if (v.isBlank()) continue;
                    grouped.add(v.trim());
                    if (g.group().equals(group)) groupCodes.add(v.trim());
                }
            }
            if ("Not grouped".equals(group)) {
                Set<String> notGrouped = new HashSet<>();
                all.forEach(n -> {
                    if (!grouped.contains(text(n, "schemeCode"))) notGrouped.add(text(n, "schemeCode"));
                });
                groupCodes = notGrouped;
            }
        }
        String needle = q == null ? "" : q.trim().toLowerCase(java.util.Locale.ROOT);
        Set<String> codes = groupCodes;
        List<JsonNode> hits = all.stream()
                .filter(n -> blank(platform) || platform.equals(text(n, "platformType")))
                .filter(n -> blank(scheme) || scheme.equals(text(n, "schemeCode")))
                .filter(n -> codes == null || codes.contains(text(n, "schemeCode")))
                .filter(n -> blank(status) || status.equals(text(n, "txnStatus")))
                .filter(n -> blank(inAccounting) || inAccounting.equals(n.path("accounting").asText("")))
                .filter(n -> matchesFields(n, fields))
                .filter(n -> needle.isEmpty() || LIST_FIELDS.stream().anyMatch(f -> text(n, f).toLowerCase(java.util.Locale.ROOT).contains(needle)))
                .sorted((a, b) -> text(b, "salesDateTime").compareTo(text(a, "salesDateTime")))
                .toList();
        int sz = Math.max(1, Math.min(size, 500));
        int pg = Math.max(0, page);
        Bucket sum = new Bucket();
        hits.forEach(n -> sum.add(text(n, "txnStatus"), n));
        out.put("total", hits.size());
        out.put("page", pg);
        out.put("size", sz);
        out.put("summary", sum.view("Total"));
        out.put("rows", hits.stream().skip((long) pg * sz).limit(sz).map(CandsApiService::row).toList());
        out.put("platforms", all.stream().map(n -> text(n, "platformType")).distinct().sorted().toList());
        out.put("schemes", all.stream().map(n -> text(n, "schemeCode")).distinct().sorted().toList());
        out.put("statuses", all.stream().map(n -> text(n, "txnStatus")).distinct().sorted().toList());
        out.put("groups", s.schemeGroups().stream().map(SchemeGroup::group).toList());
        Map<String, List<String>> options = new java.util.LinkedHashMap<>();
        for (String f : EXACT_FIELDS) {
            if ("paymentReleaseDate".equals(f)) continue;
            options.put(f, all.stream().map(n -> value(n, f)).filter(v -> !v.isEmpty()).distinct().sorted().toList());
        }
        out.put("fieldOptions", options);
        return out;
    }

    /** Applies the "Filter by" fields; unknown keys are ignored, amount must equal txnAmount.value. */
    private static boolean matchesFields(JsonNode n, Map<String, String> fields) {
        if (fields == null) return true;
        for (Map.Entry<String, String> e : fields.entrySet()) {
            String want = e.getValue() == null ? "" : e.getValue().trim();
            if (want.isEmpty()) continue;
            String key = e.getKey();
            if (FILTER_FIELDS.contains(key)) {
                if (!value(n, key).toLowerCase(java.util.Locale.ROOT).contains(want.toLowerCase(java.util.Locale.ROOT))) return false;
            } else if (EXACT_FIELDS.contains(key)) {
                if (!want.equals(value(n, key))) return false;
            } else if ("amount".equals(key)) {
                try {
                    String have = n.path("txnAmount").path("value").asText("");
                    if (have.isEmpty() || new BigDecimal(have).compareTo(new BigDecimal(want)) != 0) return false;
                } catch (NumberFormatException ex) {
                    return false;
                }
            }
        }
        return true;
    }

    /** A field as text; objects like {value, code} give their value. Empty when missing. */
    static String value(JsonNode n, String f) {
        JsonNode v = n.get(f);
        if (v == null || v.isNull()) return "";
        return v.isValueNode() ? v.asText() : v.path("value").asText("");
    }

    /** The fetched rows of the dates, or null until the C&S fetch has finished. */
    /** All fetched C&S transactions of the dates (slimmed), or null while the background fetch is still running. */
    public List<JsonNode> rows(LocalDate from, LocalDate to) {
        Map<String, Object> out = summary(from, to, false);
        return "READY".equals(out.get("state")) ? rowsFor(from, to, out) : null;
    }

    private List<JsonNode> rowsFor(LocalDate from, LocalDate to, Map<String, Object> out) {
        Object result = out.remove("result");
        ApiSettings s = environments.apiSettings();
        if (result == null || s == null) return null;
        Job job = jobs.get(s.code() + "|" + from + "|" + to + "|" + s.schemeGroups());
        return job == null ? List.of() : job.rows;
    }

    /**
     * One transaction with its life cycle: the other C&S records of the dates that share its RRN
     * (authorization, presentment, refund … as given by lifeCycleStatus), oldest first.
     */
    public Map<String, Object> transaction(LocalDate from, LocalDate to, String id) {
        Map<String, Object> out = summary(from, to, false);
        List<JsonNode> all = rowsFor(from, to, out);
        if (all == null) return out;
        JsonNode txn = all.stream().filter(n -> id.equals(value(n, "id"))).findFirst().orElse(null);
        if (txn == null) {
            out.put("found", false);
            return out;
        }
        out.put("found", true);
        out.put("txn", row(txn));
        String rrn = value(txn, "rrn");
        List<Map<String, Object>> life = rrn.isEmpty() ? List.of(row(txn)) : all.stream()
                .filter(n -> rrn.equals(value(n, "rrn")))
                .sorted(java.util.Comparator.comparing((JsonNode n) -> text(n, "salesDateTime")))
                .map(CandsApiService::row).toList();
        out.put("lifecycle", life);
        out.put("lifecycleKey", rrn.isEmpty() ? null : "rrn");
        return out;
    }

    /**
     * Payments to / from merchants: the transactions of the dates grouped by merchant, payment release date-time and
     * dbOrcrToMerchant (CREDIT / DEBIT) – one C&S payment each – with count and net amount. utr is shown when all
     * transactions of the payment carry the same one (the C&S payment reference number is not in the search data).
     */
    public Map<String, Object> payments(LocalDate from, LocalDate to, String direction, String merchant, String amount,
                                        String ref, String paymentDate, int page, int size) {
        Map<String, Object> out = summary(from, to, false);
        List<JsonNode> all = rowsFor(from, to, out);
        if (all == null) {
            out.put("rows", List.of());
            out.put("total", 0);
            return out;
        }
        Map<String, List<JsonNode>> byRef = new LinkedHashMap<>();
        long unpaid = 0;
        java.util.Set<String> directions = new java.util.TreeSet<>();
        for (JsonNode n : all) {
            String d = value(n, "dbOrcrToMerchant");
            if (!d.isEmpty()) directions.add(d);
            String released = value(n, "paymentReleaseDate");
            if (released.isEmpty()) { unpaid++; continue; }
            if (!blank(direction) && !direction.equalsIgnoreCase(d)) continue;
            byRef.computeIfAbsent(released + "|" + value(n, "merchantNumber") + "|" + d, k -> new ArrayList<>()).add(n);
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map.Entry<String, List<JsonNode>> e : byRef.entrySet()) {
            List<JsonNode> txns = e.getValue();
            JsonNode first = txns.get(0);
            BigDecimal net = BigDecimal.ZERO;
            for (JsonNode n : txns) {
                try {
                    String v = value(n, "netAmount");
                    if (!v.isEmpty()) net = net.add(new BigDecimal(v));
                } catch (NumberFormatException ignored) {
                    // a non-numeric net amount is left out of the sum
                }
            }
            Map<String, Object> m = new LinkedHashMap<>();
            java.util.Set<String> utrs = new java.util.HashSet<>();
            txns.forEach(n -> utrs.add(value(n, "utr")));
            String utr = utrs.size() == 1 ? utrs.iterator().next() : "";
            m.put("key", e.getKey());
            m.put("utr", utr);
            m.put("paymentDate", value(first, "paymentReleaseDate"));
            m.put("paymentStatus", value(first, "paymentReleaseStatusEnum"));
            m.put("direction", value(first, "dbOrcrToMerchant"));
            m.put("merchantName", value(first, "merchantName"));
            m.put("merchantNumber", value(first, "merchantNumber"));
            m.put("count", txns.size());
            m.put("netAmount", net.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString());
            m.put("currency", first.path("netAmount").path("code").asText(first.path("txnAmount").path("code").asText("")));
            if (!blank(merchant) && !value(first, "merchantNumber").contains(merchant.trim())) continue;
            if (!blank(ref) && !utr.toLowerCase(java.util.Locale.ROOT).contains(ref.trim().toLowerCase(java.util.Locale.ROOT))) continue;
            if (!blank(paymentDate) && !value(first, "paymentReleaseDate").startsWith(paymentDate.trim())) continue;
            if (!blank(amount)) {
                try {
                    if (net.compareTo(new BigDecimal(amount.trim())) != 0) continue;
                } catch (NumberFormatException ex) {
                    continue;
                }
            }
            rows.add(m);
        }
        rows.sort((a, b) -> String.valueOf(b.get("paymentDate")).compareTo(String.valueOf(a.get("paymentDate"))));
        int sz = Math.max(1, Math.min(size, 500));
        int pages = Math.max(1, (rows.size() + sz - 1) / sz);
        int pg = Math.min(Math.max(0, page), pages - 1);
        out.put("total", rows.size());
        out.put("page", pg);
        out.put("size", sz);
        out.put("rows", rows.subList(Math.min(rows.size(), pg * sz), Math.min(rows.size(), (pg + 1) * sz)));
        out.put("directions", directions);
        out.put("withoutPaymentDate", unpaid);
        return out;
    }

    private static boolean blank(String v) {
        return v == null || v.isBlank();
    }

    private static Map<String, Object> row(JsonNode n) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (String f : LIST_FIELDS) {
            JsonNode v = n.get(f);
            if (v == null || v.isNull()) continue;
            m.put(f, v.isValueNode() ? v.asText() : v.path("value").asText(v.toString()));
        }
        m.put("amount", n.path("txnAmount").path("value").asText(""));
        m.put("currency", n.path("txnAmount").path("code").asText(""));
        m.put("accounting", n.path("accounting").asText(""));
        m.put("accountingEntries", n.path("accountingEntries"));
        return m;
    }

    /**
     * Marks every fetched transaction "IN" (has accounting entries, matched on RRN) or "NOT_IN" accounting. When the
     * accounting database cannot be read, transactions stay unmarked and the reason is returned.
     */
    private Map<String, Object> markAccounting(String key, List<JsonNode> rows, LocalDate from) {
        Map<String, Object> a = new LinkedHashMap<>();
        if (!accounting.available()) {
            a.put("state", "UNAVAILABLE");
            a.put("message", "The source database of this environment is not connected");
            return a;
        }
        AccountingCache cache = accountingCache.computeIfAbsent(key, k -> new AccountingCache());
        List<String> rrns = rows.stream().map(n -> n.path("rrn").asText("")).filter(r -> !r.isBlank()).distinct().toList();
        // Transactions already found in accounting stay found; new ones and those not yet in accounting are searched.
        List<String> toCheck = rrns.stream().filter(r -> !cache.found.containsKey(r)).toList();
        boolean due = cache.at.plusSeconds(ACCOUNTING_RECHECK_SECONDS).isBefore(Instant.now());
        if (!toCheck.isEmpty() && due) {
            try {
                boolean archives = from.isBefore(LocalDate.now(IST).minusDays(ARCHIVE_AFTER_DAYS));
                AccountingLookup.Result r = accounting.entriesFor(toCheck, archives);
                cache.found.putAll(r.byRrn());
                cache.checked.addAll(toCheck);
                cache.at = Instant.now();
                Map<String, Object> last = new LinkedHashMap<>();
                last.put("database", r.database());
                last.put("collectionsScanned", r.collectionsScanned());
                last.put("archivesSearched", archives);
                last.put("ms", r.ms());
                last.put("checkedAt", cache.at.toString());
                cache.last = last;
            } catch (RuntimeException e) {
                a.put("state", "UNAVAILABLE");
                a.put("message", com.fintech.qa.csa.source.ReadOnlyMongoGateway.explain(e));
                log.warn("Accounting lookup failed: {}", a.get("message"));
                return a;
            }
        }
        long in = 0;
        long notIn = 0;
        long pending = 0;
        for (JsonNode n : rows) {
            String rrn = n.path("rrn").asText("");
            var entries = cache.found.getOrDefault(rrn, List.of());
            String mark = !entries.isEmpty() ? "IN" : cache.checked.contains(rrn) || rrn.isBlank() ? "NOT_IN" : "CHECKING";
            var o = (com.fasterxml.jackson.databind.node.ObjectNode) n;
            o.put("accounting", mark);
            o.set("accountingEntries", JSON.valueToTree(entries.stream().map(AccountingLookup.Entry::view).toList()));
            switch (mark) {
                case "IN" -> in++;
                case "NOT_IN" -> notIn++;
                default -> pending++;
            }
        }
        a.put("state", "READY");
        a.putAll(cache.last);
        a.put("matchedOn", "C&S rrn = accounting entry ae001");
        a.put("in", in);
        a.put("notIn", notIn);
        a.put("checking", pending);
        return a;
    }

    private void run(Job job, ApiSettings s, LocalDate from, LocalDate to) {
        try {
            Map<String, Object> result = new LinkedHashMap<>();
            Fetch f = fetch(s, from, to);
            List<Map<String, Object>> fetches = List.of(f.describe("ALL"));
            result.put("accounting", markAccounting(s.code() + "|" + from + "|" + to, f.rows, from));
            Map<String, List<JsonNode>> byStatus = new TreeMap<>();
            f.rows.forEach(n -> byStatus.computeIfAbsent(text(n, "txnStatus"), k -> new ArrayList<>()).add(n));
            result.put("from", from.toString());
            result.put("to", to.toString());
            result.put("fetches", fetches);
            result.put("checks", checks(byStatus, fetches, from, to));
            result.put("byPlatform", table(byStatus, n -> text(n, "platformType")));
            result.put("byScheme", table(byStatus, n -> text(n, "schemeCode")));
            result.put("byGroup", groups(byStatus, s.schemeGroups()));
            result.put("byPlatformScheme", table(byStatus, n -> text(n, "platformType") + " / " + text(n, "schemeCode")));
            result.put("byStatus", table(byStatus, n -> text(n, "txnStatus")));
            result.put("totals", totals(byStatus));
            result.put("latest", latest(f.rows));
            result.put("series", series(byStatus, from, to));
            // C&S overview: where the transactions are in their life cycle, settlement and payment to merchants
            result.put("byLifecycle", table(byStatus, n -> text(n, "lifeCycleStatus")));
            result.put("bySettlement", table(byStatus, n -> text(n, "settlementStatus")));
            result.put("byPaymentRelease", table(byStatus, n -> text(n, "paymentReleaseStatusEnum")));
            result.put("byPaymentMode", table(byStatus, n -> text(n, "paymentMode")));
            result.put("payout", payout(f.rows));
            result.put("merchants", f.rows.stream().map(n -> value(n, "merchantNumber")).filter(v -> !v.isEmpty()).distinct().count());
            job.rows = List.copyOf(f.rows);
            job.result = result;
            job.error = null;
            job.state = "READY";
        } catch (Exception e) {
            job.error = explain(e);
            job.state = "ERROR";
            log.warn("C&S API fetch for {} {}..{} failed: {}", s.code(), from, to, job.error);
        } finally {
            job.finishedAt = Instant.now();
        }
    }

    // ------------------------------------------------------------------------------------------------ HTTP

    private record Fetch(List<JsonNode> rows, int totalCount, int pages, long ms) {
        Map<String, Object> describe(String status) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("status", status);
            m.put("totalCount", totalCount);
            m.put("fetched", rows.size());
            m.put("pages", pages);
            m.put("ms", ms);
            return m;
        }
    }

    /** Every transaction in the dates: the search returns all statuses when txnStatus is left out. */
    private Fetch fetch(ApiSettings s, LocalDate from, LocalDate to) throws Exception {
        long start = System.currentTimeMillis();
        List<JsonNode> rows = new ArrayList<>();
        int total = -1;
        int page = 0;
        while (page < 2000) {
            Map<String, Object> req = new LinkedHashMap<>();
            req.put("requestType", "ALL");
            req.put("txnfromDate", from.toString());
            req.put("txntoDate", to.toString());
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("messageID", "/api/cands/transaction/search");
            body.put("requestType", "LIST");
            body.put("requestObject", req);
            body.put("pageNo", page);
            body.put("pageSize", PAGE_SIZE);
            JsonNode j = post(s.candsUrl() + "/api/cands/transaction/search", body, token(s, false));
            if (j == null) j = post(s.candsUrl() + "/api/cands/transaction/search", body, token(s, true));   // token expired
            if (j == null) throw new IllegalStateException("C&S search refused the UAM token (401/403)");
            // No records is answered with success=false and totalCount 0: an empty result, not an error.
            if (!j.path("success").asBoolean() && j.path("totalCount").asInt(-1) == 0) {
                total = 0;
                break;
            }
            if (!j.path("success").asBoolean()) throw new IllegalStateException("C&S search: " + j.path("message").asText("success=false"));
            if (total < 0) total = j.path("totalCount").asInt(-1);
            JsonNode page0 = j.path("responseObject");
            if (!page0.isArray() || page0.isEmpty()) break;
            page0.forEach(n -> { noteFields(n, ""); rows.add(slim(n)); });
            page++;
            if (rows.size() >= total) break;
        }
        return new Fetch(rows, Math.max(total, 0), page, System.currentTimeMillis() - start);
    }

    /** Names (never values) of the fields the C&S search returns, e.g. "txnAmount.value"; for mapping new screens. */
    private static final java.util.Set<String> SOURCE_FIELDS = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static void noteFields(JsonNode n, String prefix) {
        if (SOURCE_FIELDS.size() > 2000 || prefix.chars().filter(c -> c == '.').count() > 2) return;
        n.fieldNames().forEachRemaining(f -> {
            JsonNode v = n.get(f);
            SOURCE_FIELDS.add(prefix + f);
            if (v != null && v.isObject()) noteFields(v, prefix + f + ".");
            if (v != null && v.isArray() && !v.isEmpty() && v.get(0).isObject()) noteFields(v.get(0), prefix + f + "[].");
        });
    }

    public List<String> sourceFields() {
        return SOURCE_FIELDS.stream().sorted().toList();
    }

    /** Business fields shown in the transaction list. Customer name, e-mail, phone and card BIN / digits are never kept. */
    static final List<String> LIST_FIELDS = List.of("id", "platformType", "schemeCode", "txnStatus", "salesDateTime",
            "rrn", "arn", "merchantName", "merchantNumber", "terminalNumber", "paymentMode", "transactionCode",
            "invoiceNumber", "settlementStatus", "lifeCycleStatus", "netAmount", "refundAmt",
            // payment and fee fields (names as returned by the C&S search; card BIN / last 4 / customer data are never kept)
            "paymentReleaseDate", "paymentReleaseStatusEnum", "utr", "dbOrcrToMerchant", "runNumber", "inputSourceId",
            "fileFlag", "authCode", "paymentMethod", "transactionStatus", "sourceChannel", "bankName", "currencyCodeTxn",
            "calculatedMdrAmt", "calculatedGstAmt", "calculatedAggregatorShare", "fee", "settlementFee", "cgst", "sgst",
            "igst", "discount", "errorCode", "errorDescription", "txnModelKey");

    /** Keeps only the fields used for counting – drops customer names, e-mail, phone, card BIN / last 4 digits. */
    private static JsonNode slim(JsonNode n) {
        var o = JSON.createObjectNode();
        for (String f : LIST_FIELDS) {
            if (n.has(f)) o.set(f, n.get(f));
        }
        if (n.has("txnAmount")) o.set("txnAmount", n.get("txnAmount"));
        return o;
    }

    /** The active environment's C&S API settings (null when none is active). */
    ApiSettings apiSettings() {
        return environments.apiSettings();
    }

    /** POST to a C&S API path with the UAM bearer, renewing the token once if it was refused. */
    JsonNode callCands(ApiSettings s, String path, Object body) throws Exception {
        return call(s, s.candsUrl(), path, body);
    }

    /** POST to another Toucan application (acquiring ops, switch) with the same UAM bearer. */
    JsonNode call(ApiSettings s, String baseUrl, String path, Object body) throws Exception {
        JsonNode j = post(baseUrl + path, body, token(s, false));
        if (j == null) j = post(baseUrl + path, body, token(s, true));
        if (j == null) throw new IllegalStateException(path + " refused the UAM token (401/403)");
        return j;
    }

    /** A file as the C&S application serves it for download. */
    public record FileDownload(String fileName, String contentType, byte[] body) {}

    private static final java.util.regex.Pattern SAFE_NAME = java.util.regex.Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,200}");
    private static final java.util.regex.Pattern SAFE_FLAG = java.util.regex.Pattern.compile("[A-Z][A-Z0-9_]{0,60}");

    /**
     * One scheme file, report or payment file, read from C&S exactly as its own screens download it:
     * GET /api/clearing/reports/download/{generation date}/{file name}/{file flag}. Read-only; the bytes are passed
     * through and never stored or logged (scheme files carry card numbers).
     */
    public FileDownload downloadFile(java.time.LocalDate date, String fileName, String fileFlag) throws Exception {
        if (fileName == null || !SAFE_NAME.matcher(fileName).matches() || fileName.contains(".."))
            throw new IllegalArgumentException("Not a C&S file name");
        if (fileFlag == null || !SAFE_FLAG.matcher(fileFlag).matches()) throw new IllegalArgumentException("Not a C&S file flag");
        ApiSettings s = apiSettings();
        if (s == null || !s.configured()) throw new IllegalStateException("Enter the C&S API settings on the Configuration page");
        String url = s.candsUrl() + "/api/clearing/reports/download/" + date + "/" + fileName + "/" + fileFlag;
        FileDownload f = get(url, fileName, token(s, false));
        if (f == null) f = get(url, fileName, token(s, true));
        if (f == null) throw new IllegalStateException("C&S refused the UAM token for the file download (401/403)");
        return f;
    }

    private FileDownload get(String url, String fallbackName, String bearer) throws Exception {
        var req = new org.apache.hc.client5.http.classic.methods.HttpGet(url);
        req.setHeader("Accept", "*/*");
        req.setHeader("Authorization", "Bearer " + bearer);
        return http.execute(req, r -> {
            int code = r.getCode();
            byte[] body = r.getEntity() == null ? new byte[0] : org.apache.hc.core5.http.io.entity.EntityUtils.toByteArray(r.getEntity());
            if (code == 401 || code == 403) return null;
            if (code == 404) throw new java.util.NoSuchElementException("C&S says the file is not present");
            if (code != 200) throw new IllegalStateException("C&S file download returned HTTP " + code);
            String name = fallbackName;
            var cd = r.getFirstHeader("Content-Disposition");
            if (cd != null) {
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("filename=\"?([^\";]+)\"?").matcher(cd.getValue());
                if (m.find() && SAFE_NAME.matcher(m.group(1).trim()).matches()) name = m.group(1).trim();
            }
            var ct = r.getFirstHeader("Content-Type");
            return new FileDownload(name, ct == null ? "application/octet-stream" : ct.getValue(), body);
        });
    }

    static String describeError(Exception e) {
        return explain(e);
    }

    private String token(ApiSettings s, boolean renew) throws Exception {
        Token t = tokens.get(s.code());
        if (!renew && t != null && Instant.now().isBefore(t.expires())) return t.value();
        Map<String, Object> body = Map.of("messageID", "/api/uam/auth/login",
                "requestObject", Map.of("identifier", s.username(), "password", s.password()));
        JsonNode j = post(s.uamUrl() + "/api/uam/auth/login", body, null);
        if (j == null || !j.path("success").asBoolean() || j.path("access_token").asText("").isEmpty()) {
            throw new IllegalStateException("UAM login failed: " + (j == null ? "401/403" : j.path("message").asText("no access_token")));
        }
        long expiresIn = j.path("expires_in").asLong(300);
        tokens.put(s.code(), new Token(j.path("access_token").asText(), Instant.now().plusSeconds(Math.max(30, expiresIn - 60))));
        return tokens.get(s.code()).value();
    }

    /** POST JSON; returns null on 401/403 so the caller can renew the token. */
    private JsonNode post(String url, Object body, String bearer) throws Exception {
        var req = new org.apache.hc.client5.http.classic.methods.HttpPost(url);
        req.setHeader("Accept", "application/json");
        if (bearer != null) req.setHeader("Authorization", "Bearer " + bearer);
        req.setEntity(new org.apache.hc.core5.http.io.entity.StringEntity(JSON.writeValueAsString(body),
                org.apache.hc.core5.http.ContentType.APPLICATION_JSON));
        return http.execute(req, r -> {
            int code = r.getCode();
            String text = r.getEntity() == null ? "" : org.apache.hc.core5.http.io.entity.EntityUtils.toString(r.getEntity());
            if (code == 401 || code == 403) return null;
            if (code != 200) throw new IllegalStateException(URI.create(url).getPath() + " returned HTTP " + code);
            return JSON.readTree(text);
        });
    }

    private static String explain(Exception e) {
        Throwable c = e;
        while (c.getCause() != null) c = c.getCause();
        String m = String.valueOf(c.getMessage());
        if (c instanceof java.net.ConnectException || c instanceof java.nio.channels.UnresolvedAddressException
                || c instanceof java.net.UnknownHostException || m.contains("unreachable")) {
            return "Cannot reach the C&S / UAM server – check the VPN (" + c.getClass().getSimpleName() + ")";
        }
        if (c instanceof java.net.SocketTimeoutException || c instanceof org.apache.hc.client5.http.ConnectTimeoutException) {
            return "The C&S API did not answer in time – try again";
        }
        if (c instanceof java.net.http.HttpTimeoutException) return "The C&S API did not answer in time – try again";
        return m.replaceAll("eyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]*", "[token]");
    }

    // ------------------------------------------------------------------------------------------------ aggregation

    private static final class Bucket {
        long success;
        long failed;
        long other;
        long inAccounting;
        long notInAccounting;
        final Map<String, Long> statuses = new TreeMap<>();
        final Map<String, BigDecimal> successAmount = new TreeMap<>();
        final Map<String, BigDecimal> failedAmount = new TreeMap<>();
        final Map<String, BigDecimal> otherAmount = new TreeMap<>();

        void add(String status, JsonNode n) {
            statuses.merge(status, 1L, Long::sum);
            String acc = n.path("accounting").asText("");
            if ("IN".equals(acc)) inAccounting++;
            else if ("NOT_IN".equals(acc)) notInAccounting++;
            Map<String, BigDecimal> amounts;
            if ("SUCCESS".equals(status)) {
                success++;
                amounts = successAmount;
            } else if ("FAILED".equals(status)) {
                failed++;
                amounts = failedAmount;
            } else {
                other++;
                amounts = otherAmount;
            }
            JsonNode v = n.path("txnAmount").path("value");
            if (v.isNumber() || v.isTextual()) {
                try {
                    amounts.merge(text(n.path("txnAmount"), "code"), new BigDecimal(v.asText()), BigDecimal::add);
                } catch (NumberFormatException ignored) {
                    // not a number – counted, amount not added
                }
            }
        }

        Map<String, Object> view(String key) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("key", key);
            m.put("success", success);
            m.put("failed", failed);
            m.put("other", other);
            m.put("total", success + failed + other);
            m.put("statuses", statuses);
            m.put("inAccounting", inAccounting);
            m.put("notInAccounting", notInAccounting);
            m.put("successAmount", fmt(successAmount));
            m.put("failedAmount", fmt(failedAmount));
            m.put("otherAmount", fmt(otherAmount));
            return m;
        }
    }

    private interface Key {
        String of(JsonNode n);
    }

    /** Net amount to merchants by dbOrcrToMerchant and paymentReleaseStatusEnum: count, net amount, merchants. */
    private static List<Map<String, Object>> payout(List<JsonNode> rows) {
        Map<String, Object[]> by = new TreeMap<>();   // key -> {count, net, merchants}
        for (JsonNode n : rows) {
            String dir = value(n, "dbOrcrToMerchant");
            if (dir.isEmpty()) continue;
            String st = value(n, "paymentReleaseStatusEnum");
            Object[] a = by.computeIfAbsent(dir + "|" + (st.isEmpty() ? "(missing)" : st), k -> new Object[]{0L, BigDecimal.ZERO, new java.util.HashSet<String>()});
            a[0] = (long) a[0] + 1;
            try {
                String v = value(n, "netAmount");
                if (!v.isEmpty()) a[1] = ((BigDecimal) a[1]).add(new BigDecimal(v));
            } catch (NumberFormatException ignored) {
                // a non-numeric net amount is left out of the sum
            }
            @SuppressWarnings("unchecked") Set<String> m = (Set<String>) a[2];
            m.add(value(n, "merchantNumber"));
        }
        List<Map<String, Object>> out = new ArrayList<>();
        by.forEach((k, a) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("direction", k.substring(0, k.indexOf('|')));
            m.put("status", k.substring(k.indexOf('|') + 1));
            m.put("count", a[0]);
            m.put("net", ((BigDecimal) a[1]).setScale(2, java.math.RoundingMode.HALF_UP).toPlainString());
            m.put("merchants", ((Set<?>) a[2]).size());
            out.add(m);
        });
        return out;
    }

    private static List<Map<String, Object>> table(Map<String, List<JsonNode>> byStatus, Key key) {
        Map<String, Bucket> by = new TreeMap<>();
        byStatus.forEach((status, rows) -> rows.forEach(n -> by.computeIfAbsent(key.of(n), k -> new Bucket()).add(status, n)));
        List<Map<String, Object>> out = new ArrayList<>();
        by.forEach((k, b) -> out.add(b.view(k)));
        out.sort((a, b) -> Long.compare((long) b.get("total"), (long) a.get("total")));
        return out;
    }

    private static List<Map<String, Object>> groups(Map<String, List<JsonNode>> byStatus, List<SchemeGroup> groups) {
        Map<String, String> codeToGroup = new LinkedHashMap<>();
        Map<String, Bucket> buckets = new LinkedHashMap<>();
        Map<String, String> codes = new LinkedHashMap<>();
        for (SchemeGroup g : groups) {
            buckets.put(g.group(), new Bucket());
            codes.put(g.group(), g.values() == null ? "" : g.values());
            if (g.values() != null) for (String v : g.values().split(",")) if (!v.isBlank()) codeToGroup.put(v.trim(), g.group());
        }
        Bucket other = new Bucket();
        Set<String> otherCodes = new java.util.TreeSet<>();
        byStatus.forEach((status, rows) -> rows.forEach(n -> {
            String code = text(n, "schemeCode");
            String g = codeToGroup.get(code);
            if (g == null) {
                other.add(status, n);
                otherCodes.add(code);
            } else {
                buckets.get(g).add(status, n);
            }
        }));
        List<Map<String, Object>> out = new ArrayList<>();
        buckets.forEach((g, b) -> {
            Map<String, Object> v = b.view(g);
            v.put("codes", codes.get(g));
            if (codes.get(g).isBlank()) v.put("note", "no schemeCode configured");
            out.add(v);
        });
        if (other.success + other.failed + other.other > 0) {
            Map<String, Object> v = other.view("Not grouped");
            v.put("codes", String.join(", ", otherCodes));
            v.put("note", "add these codes to a group on the Configuration page");
            out.add(v);
        }
        return out;
    }

    private static Map<String, Object> totals(Map<String, List<JsonNode>> byStatus) {
        Bucket all = new Bucket();
        byStatus.forEach((status, rows) -> rows.forEach(n -> all.add(status, n)));
        Map<String, Object> m = all.view("Total");
        m.put("approvalRate", all.success + all.failed + all.other == 0 ? null
                : BigDecimal.valueOf(all.success * 100.0 / (all.success + all.failed + all.other)).setScale(1, RoundingMode.HALF_UP) + "%");
        return m;
    }

    private static List<Map<String, Object>> checks(Map<String, List<JsonNode>> byStatus, List<Map<String, Object>> fetches,
                                                    LocalDate from, LocalDate to) {
        List<Map<String, Object>> out = new ArrayList<>();
        List<JsonNode> rows = byStatus.values().stream().flatMap(List::stream).toList();
        int expected = (int) fetches.get(0).get("totalCount");
        out.add(check("all pages fetched (records = totalCount)", rows.size() == expected, rows.size() + " of " + expected));
        Set<String> ids = new HashSet<>();
        long dup = rows.stream().filter(n -> !ids.add(text(n, "id"))).count();
        out.add(check("no duplicate records", dup == 0, dup + " duplicate(s)"));
        long outside = rows.stream().filter(n -> {
            String d = text(n, "salesDateTime");
            try {
                LocalDate x = LocalDate.parse(d.substring(0, 10));
                return x.isBefore(from) || x.isAfter(to);
            } catch (RuntimeException e) {
                return true;
            }
        }).count();
        out.add(check("every record is within the requested dates", outside == 0, outside + " outside"));
        long noStatus = byStatus.getOrDefault("(missing)", List.of()).size();
        out.add(check("every record has a txnStatus", noStatus == 0, noStatus + " without txnStatus"));
        return out;
    }

    /** The newest transactions, with counting fields only (no customer or card data). */
    private static List<Map<String, Object>> latest(List<JsonNode> rows) {
        return rows.stream()
                .sorted((a, b) -> text(b, "salesDateTime").compareTo(text(a, "salesDateTime")))
                .limit(50)
                .map(n -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", text(n, "id"));
                    m.put("salesDateTime", text(n, "salesDateTime"));
                    m.put("platformType", text(n, "platformType"));
                    m.put("schemeCode", text(n, "schemeCode"));
                    m.put("txnStatus", text(n, "txnStatus"));
                    m.put("amount", n.path("txnAmount").path("value").asText(""));
                    m.put("currency", n.path("txnAmount").path("code").asText(""));
                    m.put("accounting", n.path("accounting").asText(""));
                    return m;
                }).toList();
    }

    /**
     * Counts over time for the trend lines: per hour (IST sales time) for a single day – up to the current hour when
     * that day is today – otherwise per day. Every slot is present, zero when nothing happened in it.
     */
    private static Map<String, Object> series(Map<String, List<JsonNode>> byStatus, LocalDate from, LocalDate to) {
        boolean hourly = from.equals(to);
        Map<String, Bucket> slots = new LinkedHashMap<>();
        if (hourly) {
            int last = from.equals(LocalDate.now(IST)) ? java.time.LocalTime.now(IST).getHour() : 23;
            for (int h = 0; h <= last; h++) slots.put(String.format("%02d:00", h), new Bucket());
        } else {
            for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) slots.put(d.toString(), new Bucket());
        }
        byStatus.forEach((status, rows) -> rows.forEach(n -> {
            String t = text(n, "salesDateTime");
            String key;
            try {
                key = hourly ? t.substring(11, 13) + ":00" : t.substring(0, 10);
            } catch (RuntimeException e) {
                return;
            }
            Bucket b = slots.get(key);
            if (b == null && hourly) b = slots.computeIfAbsent(key, k -> new Bucket());
            if (b != null) b.add(status, n);
        }));
        List<Map<String, Object>> points = new ArrayList<>();
        slots.forEach((k, b) -> points.add(b.view(k)));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("unit", hourly ? "HOUR" : "DAY");
        m.put("points", points);
        return m;
    }

    private static Map<String, Object> check(String name, boolean ok, String detail) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("passed", ok);
        if (!ok) m.put("detail", detail);
        return m;
    }

    static String text(JsonNode n, String field) {
        JsonNode v = n.get(field);
        return v == null || v.isNull() || v.asText().isEmpty() ? "(missing)" : v.asText();
    }

    private static Map<String, String> fmt(Map<String, BigDecimal> m) {
        Map<String, String> out = new TreeMap<>();
        m.forEach((k, v) -> out.put(k, v.setScale(2, RoundingMode.HALF_UP).toPlainString()));
        return out;
    }
}
