package com.fintech.qa.csa.candsapi;

import com.fasterxml.jackson.databind.JsonNode;
import com.fintech.qa.csa.configuration.EnvironmentService.ApiSettings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * The same transaction on the acquiring platform and on the switch, found by RRN and compared field by field with the
 * C&S record. Read-only, with the environment's UAM login:
 * <ul>
 *   <li>Acquiring (Acq): {@code POST <acquiring URL>/api/idx/pay/txninitlogger/getall}; processor names from
 *       {@code /api/idx/rul/processor/getall}. Its fields are generic; their meaning was taken from matching values
 *       against C&S records (text5 = RRN, amount1 = amount, text12 = auth code, text2 = terminal, text4 = MID,
 *       text16 = scheme, text17 = processor, text13 = response code, dateTime1 = initiation time).</li>
 *   <li>Switch: {@code POST <switch URL>/api/v1/elasticsearch/getall/swtterminalauthtracker}. The switch carries
 *       SMART_PAY transactions only, so other platforms are "not applicable".</li>
 * </ul>
 * Card numbers (masked or not), customer IPs and processor keys are never read into the result.
 */
@Service
public class AcqTransactionService {

    private static final Logger log = LoggerFactory.getLogger(AcqTransactionService.class);
    static final String ACQ_LOG = "/api/idx/pay/txninitlogger/getall";
    static final String PROCESSORS = "/api/idx/rul/processor/getall";
    static final String SWITCH_LOG = "/api/v1/elasticsearch/getall/swtterminalauthtracker";
    static final String SWITCH_PLATFORM = "SMART_PAY";
    private static final int PAGE = 200;
    private static final int MAX_PAGES = 60;                 // newest 12,000 records when the API cannot filter by RRN
    private static final Duration WINDOW = Duration.ofMinutes(15);
    private static final ZoneId IST = CandsApiService.IST;

    private final CandsApiService api;
    private final Map<String, Cached> pages = new ConcurrentHashMap<>();
    private volatile Cached processors;
    /** Whether a source filters on RRN in the request (learned on first use per environment and source). */
    private final Map<String, Boolean> filters = new ConcurrentHashMap<>();

    private record Cached(Instant at, List<JsonNode> rows) { }

    public AcqTransactionService(CandsApiService api) {
        this.api = api;
    }

    /** C&S transaction (from the C&S data of the dates) with its acquiring and switch records and the comparisons. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> validate(LocalDate from, LocalDate to, String id) {
        Map<String, Object> detail = api.transaction(from, to, id);
        Map<String, Object> out = new LinkedHashMap<>();
        if (!Boolean.TRUE.equals(detail.get("found"))) {
            out.put("state", detail.getOrDefault("state", "LOADING"));
            out.put("found", detail.get("found"));
            return out;
        }
        Map<String, Object> cs = (Map<String, Object>) detail.get("txn");
        ApiSettings s = api.apiSettings();
        out.put("state", "READY");
        String rrn = str(cs.get("rrn"));
        LocalDateTime sale = parse(str(cs.get("salesDateTime")));
        out.put("acq", acq(s, cs, rrn, sale));
        out.put("switch", SWITCH_PLATFORM.equalsIgnoreCase(str(cs.get("platformType")))
                ? switchSide(s, cs, rrn, sale)
                : section("NOT_APPLICABLE", "The switch carries SMART_PAY transactions only; this one is " + str(cs.get("platformType"))));
        return out;
    }

    private static Map<String, Object> section(String state, String message) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("state", state);
        m.put("message", message);
        return m;
    }

    // ------------------------------------------------------------------------------------------------ acquiring

    private Map<String, Object> acq(ApiSettings s, Map<String, Object> cs, String rrn, LocalDateTime sale) {
        if (s == null || !s.configured() || blank(s.acqUrl())) return section("NOT_CONFIGURED", "Set the Acquiring (Ops) URL in Configuration");
        if (rrn.isEmpty()) return section("READY", "The C&S transaction has no RRN to look up");
        try {
            Search r = find(s, "acq", rrn, sale,
                    (filter) -> acqCall(s, 0, 50, filter), (p) -> acqCall(s, p, PAGE, null),
                    n -> n.path("text5").asText(), n -> n.path("dateTime1").asLong(Long.MAX_VALUE));
            JsonNode n = r.rows.isEmpty() ? null : r.rows.get(0);
            Map<String, Object> out = section("READY", n != null ? null : r.message("acquiring"));
            out.put("searched", r.searched);
            out.put("matches", r.rows.size());
            out.put("record", n == null ? null : acqView(n));
            out.put("checks", n == null ? List.of() : acqChecks(cs, n, sale, processorNames(s)));
            return out;
        } catch (Exception e) {
            log.warn("Acquiring lookup failed: {}", CandsApiService.describeError(e));
            return section("ERROR", "Acquiring log: " + CandsApiService.describeError(e));
        }
    }

    private List<JsonNode> acqCall(ApiSettings s, int page, int size, String rrn) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("messageID", ACQ_LOG);
        body.put("requestType", "LIST");
        if (rrn != null) body.put("requestObject", Map.of("text5", rrn));
        body.put("pageNo", page);
        body.put("pageSize", size);
        body.put("sort", Map.of("field1", "dateTime1", "directionField1", "DESC"));
        JsonNode j = api.call(s, s.acqUrl(), ACQ_LOG, body);
        if (!j.path("success").asBoolean()) throw new IllegalStateException("success=false");
        return list(j.path("object").path("content"));
    }

    /** Processor names configured on the acquiring platform (names only). */
    private List<String> processorNames(ApiSettings s) {
        Cached c = processors;
        if (c == null || c.at.plusSeconds(600).isBefore(Instant.now())) {
            try {
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("messageID", PROCESSORS);
                body.put("requestType", "LIST");
                body.put("pageNo", 0);
                body.put("pageSize", 500);
                c = new Cached(Instant.now(), list(api.call(s, s.acqUrl(), PROCESSORS, body).path("object").path("content")));
                processors = c;
            } catch (Exception e) {
                log.warn("Processor list failed: {}", CandsApiService.describeError(e));
                return null;
            }
        }
        return c.rows.stream().map(n -> n.path("text3").asText("")).filter(x -> !x.isBlank()).distinct().toList();
    }

    /** The acquiring record without card or customer data. */
    static Map<String, Object> acqView(JsonNode n) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("Initiated", time(n.path("dateTime1")));
        m.put("Responded", time(n.path("dateTime2")));
        m.put("Approval code", n.path("text12").asText(""));
        m.put("Type", n.path("text14").asText(""));
        m.put("Channel", n.path("text6").asText(""));
        m.put("Reference", n.path("text7").asText(""));
        return m;
    }

    static List<Map<String, Object>> acqChecks(Map<String, Object> cs, JsonNode acq, LocalDateTime sale, List<String> processors) {
        List<Map<String, Object>> out = new ArrayList<>();
        String csAmount = str(cs.get("amount"));
        String acqAmount = acq.path("amount1").asText("");
        out.add(check("Amount", csAmount, acqAmount, sameAmount(csAmount, acqAmount)));
        out.add(check("Currency", str(cs.get("currency")), acq.path("text11").asText(""), null));
        // C&S "authCode" holds the 2-digit response code (00 = approved), so it is compared with the response code.
        out.add(check("Response code (C&S authCode)", str(cs.get("authCode")), acq.path("text13").asText(""), null));
        out.add(check("MID", str(cs.get("merchantNumber")), acq.path("text4").asText(""), null));
        out.add(check("Terminal", str(cs.get("terminalNumber")), acq.path("text2").asText(""), null));
        out.add(check("Scheme", str(cs.get("schemeCode")), acq.path("text16").asText(""), null));
        String platform = str(cs.get("platformType"));
        String processor = acq.path("text17").asText("");
        out.add(check("Processor", platform, processor, norm(platform).equals(norm(processor))));
        out.add(status(str(cs.get("txnStatus")), acq.path("text13").asText("")));
        out.add(time(sale, local(acq.path("dateTime1"))));
        if (processors != null && !processor.isEmpty()) {
            boolean known = processors.stream().anyMatch(p -> p.equalsIgnoreCase(processor));
            Map<String, Object> m = check("Processor configured", processor, known ? processor : "", known);
            m.put("note", known ? "in the acquiring processor list" : "not in the acquiring processor list");
            out.add(m);
        }
        return out;
    }

    // ------------------------------------------------------------------------------------------------ switch

    private Map<String, Object> switchSide(ApiSettings s, Map<String, Object> cs, String rrn, LocalDateTime sale) {
        if (s == null || !s.configured() || blank(s.switchUrl())) return section("NOT_CONFIGURED", "Set the Switch URL in Configuration");
        if (rrn.isEmpty()) return section("READY", "The C&S transaction has no RRN to look up");
        try {
            Search r = find(s, "switch", rrn, sale,
                    (filter) -> switchCall(s, 0, 50, filter), (p) -> switchCall(s, p, PAGE, null),
                    n -> n.path("rrn").asText(), n -> instant(n.path("txnCompleteDateTime").asText("")));
            JsonNode n = r.rows.isEmpty() ? null : r.rows.get(0);
            Map<String, Object> out = section("READY", n != null ? null : r.message("switch"));
            out.put("searched", r.searched);
            out.put("matches", r.rows.size());
            out.put("record", n == null ? null : switchView(n));
            out.put("checks", n == null ? List.of() : switchChecks(cs, n, sale));
            return out;
        } catch (Exception e) {
            log.warn("Switch lookup failed: {}", CandsApiService.describeError(e));
            return section("ERROR", "Switch: " + CandsApiService.describeError(e));
        }
    }

    private List<JsonNode> switchCall(ApiSettings s, int page, int size, String rrn) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("size", size);
        body.put("sortField", "id");
        body.put("sortOrder", "DESC");
        body.put("page", page);
        if (rrn != null) body.put("rrn", rrn);
        JsonNode j = api.call(s, s.switchUrl(), SWITCH_LOG, body);
        if (!j.path("success").asBoolean()) throw new IllegalStateException(j.path("message").asText("success=false"));
        return list(j.path("responseObject").path("records"));
    }

    static Map<String, Object> switchView(JsonNode n) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("Completed", time(instant(n.path("txnCompleteDateTime").asText(""))));
        m.put("Sale date", n.path("saleDate").asText(""));
        m.put("Type", n.path("txnType").asText(""));
        m.put("Terminal type", n.path("terminalType").asText(""));
        m.put("Switch status", n.path("transactionStatus").asText(""));
        return m;
    }

    static List<Map<String, Object>> switchChecks(Map<String, Object> cs, JsonNode sw, LocalDateTime sale) {
        List<Map<String, Object>> out = new ArrayList<>();
        String csAmount = str(cs.get("amount"));
        String swAmount = sw.path("amount").asText("");
        out.add(check("Amount", csAmount, swAmount, sameAmount(csAmount, swAmount)));
        out.add(check("MID", str(cs.get("merchantNumber")), sw.path("merchantNumber").asText(""), null));
        out.add(check("Merchant name", str(cs.get("merchantName")), sw.path("merchantName").asText(""), null));
        out.add(check("Terminal", str(cs.get("terminalNumber")), sw.path("terminalNumber").asText(""), null));
        out.add(check("Scheme", str(cs.get("schemeCode")), sw.path("schemeCode").asText(""), null));
        out.add(check("Invoice number", str(cs.get("invoiceNumber")), sw.path("invoiceNumber").asText(""), null));
        out.add(check("Response code (C&S authCode)", str(cs.get("authCode")), sw.path("authResponseCode").asText(""), null));
        out.add(status(str(cs.get("txnStatus")), sw.path("authResponseCode").asText("")));
        String st = sw.path("transactionStatus").asText("");
        String csSt = str(cs.get("txnStatus"));
        out.add(check("Switch status", csSt, st, csSt.isEmpty() || st.isEmpty() ? null
                : "SUCCESS".equalsIgnoreCase(csSt) == "APPROVED".equalsIgnoreCase(st)));
        long at = instant(sw.path("txnCompleteDateTime").asText(""));
        out.add(time(sale, at == Long.MAX_VALUE ? null : LocalDateTime.ofInstant(Instant.ofEpochMilli(at), IST)));
        return out;
    }

    // ------------------------------------------------------------------------------------------------ search

    private interface Fetch<T> { List<JsonNode> get(T arg) throws Exception; }

    private record Search(List<JsonNode> rows, int searched, boolean complete) {
        String message(String side) {
            return complete ? "No " + side + " record with this RRN" : "Not in the newest " + searched + " " + side + " records (the search stops there)";
        }
    }

    /** By an RRN filter when the source honours it, otherwise newest first until the records are older than the sale. */
    private Search find(ApiSettings s, String source, String rrn, LocalDateTime sale, Fetch<String> filtered, Fetch<Integer> page,
                        Function<JsonNode, String> rrnOf, Function<JsonNode, Long> millisOf) throws Exception {
        String key = s.code() + "|" + source;
        if (!Boolean.FALSE.equals(filters.get(key))) {
            List<JsonNode> rows = filtered.get(rrn);
            boolean worked = !rows.isEmpty() && rows.stream().allMatch(n -> rrn.equals(rrnOf.apply(n)));
            if (worked) {
                filters.put(key, true);
                return new Search(rows, rows.size(), true);
            }
            // a non-matching first row means the filter was ignored; an empty result proves nothing, so scan
            if (!rows.isEmpty()) filters.put(key, false);
        }
        Instant stop = sale == null ? null : sale.atZone(IST).toInstant().minus(WINDOW);
        List<JsonNode> hits = new ArrayList<>();
        int searched = 0;
        for (int p = 0; p < MAX_PAGES; p++) {
            String pk = key + "|" + p;
            Cached c = pages.get(pk);
            if (c == null || c.at.plusSeconds(60).isBefore(Instant.now())) {
                c = new Cached(Instant.now(), page.get(p));
                pages.put(pk, c);
            }
            List<JsonNode> rows = c.rows;
            searched += rows.size();
            for (JsonNode n : rows) if (rrn.equals(rrnOf.apply(n))) hits.add(n);
            if (!hits.isEmpty() || rows.isEmpty()) return new Search(hits, searched, true);
            long oldest = millisOf.apply(rows.get(rows.size() - 1));
            if (stop != null && oldest < stop.toEpochMilli()) return new Search(hits, searched, true);
        }
        return new Search(hits, searched, false);
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private static Map<String, Object> status(String csStatus, String rc) {
        Boolean ok = csStatus.isEmpty() || rc.isEmpty() ? null : "SUCCESS".equalsIgnoreCase(csStatus) == "00".equals(rc);
        return check("Status / response code", csStatus, rc.isEmpty() ? "" : rc + ("00".equals(rc) ? " (approved)" : ""), ok);
    }

    private static Map<String, Object> time(LocalDateTime sale, LocalDateTime other) {
        Boolean ok = sale == null || other == null ? null : Math.abs(Duration.between(other, sale).toSeconds()) <= 300;
        Map<String, Object> t = check("Time", sale == null ? "" : sale.toString(), other == null ? "" : other.toString(), ok);
        if (ok != null) t.put("note", "difference " + Math.abs(Duration.between(other, sale).toSeconds()) + " s (5 min allowed)");
        return t;
    }

    private static Map<String, Object> check(String name, String cs, String other, Boolean ok) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("check", name);
        m.put("cands", cs);
        m.put("other", other);
        if (ok == null) ok = cs.isEmpty() || other.isEmpty() ? null : cs.trim().equalsIgnoreCase(other.trim());
        m.put("result", ok == null ? "NOT_COMPARED" : ok ? "MATCH" : "MISMATCH");
        return m;
    }

    static boolean sameAmount(String a, String b) {
        try {
            return new BigDecimal(a).compareTo(new BigDecimal(b)) == 0;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** "SMART_PAY" and "SmartPay" are the same processor. */
    static String norm(String s) {
        return s.replaceAll("[^A-Za-z0-9]", "").toLowerCase(Locale.ROOT);
    }

    private static List<JsonNode> list(JsonNode arr) {
        List<JsonNode> out = new ArrayList<>();
        arr.forEach(out::add);
        return out;
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static String str(Object o) {
        return o == null || "(missing)".equals(String.valueOf(o)) ? "" : String.valueOf(o);
    }

    private static LocalDateTime parse(String v) {
        try {
            return v.isEmpty() ? null : LocalDateTime.parse(v.length() > 19 ? v.substring(0, 19) : v);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static long instant(String iso) {
        try {
            return Instant.parse(iso).toEpochMilli();
        } catch (RuntimeException e) {
            return Long.MAX_VALUE;
        }
    }

    private static LocalDateTime local(JsonNode ms) {
        return ms.isNumber() ? LocalDateTime.ofInstant(Instant.ofEpochMilli(ms.asLong()), IST) : null;
    }

    private static String time(JsonNode ms) {
        LocalDateTime t = local(ms);
        return t == null ? null : t.toString();
    }

    private static String time(long ms) {
        return ms == Long.MAX_VALUE ? null : LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), IST).toString();
    }
}
