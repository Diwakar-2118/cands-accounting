package com.fintech.qa.csa.candsapi;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.fintech.qa.csa.configuration.EnvironmentService.ApiSettings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.io.InputStream;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * C&S scheme files (Transactions → Scheme Files), read-only through POST /api/clearing/getallfiles, checked against
 * the daily outgoing-file plan in cands/scheme-files.yml: generated, status, flag, name time = file time, .ipm/.blk pairs.
 */
@Service
public class SchemeFilesService {

    private static final Logger log = LoggerFactory.getLogger(SchemeFilesService.class);
    private static final String PATH = "/api/clearing/getallfiles";
    private static final int PAGE_SIZE = 100;

    public static final class Plan {
        public String source;
        public String generatedStatus;
        public NameTimestamp nameTimestamp;
        public TransactionRule transactions;
        public List<Item> expected = new ArrayList<>();
        public List<Item> optional = new ArrayList<>();
    }

    public static final class TransactionRule {
        public int salesDayOffset = -1;
        public List<String> lifeCycleStatus = new ArrayList<>();
        public List<String> txnStatus = new ArrayList<>();
    }

    public static final class NameTimestamp {
        public String regex;
        public String format;
        public int toleranceMinutes;
    }

    public static final class Item {
        public String id;
        public String name;
        public String flag;
        public String pattern;
        public String companion;
        public String note;
        public String transactionFlag;
        public String when = "DAILY";
        public List<String> days = new ArrayList<>(List.of("MON", "TUE", "WED", "THU", "FRI", "SAT", "SUN"));
        Pattern compiled;

        boolean matches(String fileName) {
            return fileName != null && compiled.matcher(fileName).matches();
        }

        boolean scheduled(LocalDate d) {
            return days.contains(d.getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.ENGLISH).toUpperCase(Locale.ROOT));
        }
    }

    /** One row of the Scheme Files screen; only these fields are kept. */
    public record FileRow(String id, String fileName, String localTxnDate, String fileStatus, String fileFlag,
                          String fileTime, String platFormType) {
        LocalDateTime at() {
            try {
                return localTxnDate == null ? null : LocalDateTime.parse(localTxnDate);
            } catch (Exception e) {
                return null;
            }
        }

        LocalDate day() {
            LocalDateTime t = at();
            return t == null ? null : t.toLocalDate();
        }

        boolean outgoing() {
            return fileFlag != null && fileFlag.toUpperCase(Locale.ROOT).startsWith("OUTGOING");
        }
    }

    private record Cached(Instant at, List<FileRow> rows) {}

    private final CandsApiService api;
    private final Plan plan;
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    private final SchemeFileBugs bugs;

    public SchemeFilesService(CandsApiService api, org.springframework.beans.factory.ObjectProvider<SchemeFileBugs> bugs) {
        this.api = api;
        this.bugs = bugs.getIfAvailable();
        this.plan = load(new ClassPathResource("cands/scheme-files.yml"));
    }

    static Plan load(ClassPathResource resource) {
        try (InputStream in = resource.getInputStream()) {
            Plan p = new ObjectMapper(new YAMLFactory()).configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, true)
                    .readValue(in, Plan.class);
            for (Item i : p.expected) i.compiled = Pattern.compile(i.pattern);
            for (Item i : p.optional) i.compiled = Pattern.compile(i.pattern);
            return p;
        } catch (Exception e) {
            throw new IllegalStateException("Cannot read " + resource.getPath() + ": " + e.getMessage(), e);
        }
    }

    Plan plan() {
        return plan;
    }

    public Map<String, Object> schemeFiles(LocalDate from, LocalDate to, boolean refresh) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (to.isBefore(from)) throw new IllegalArgumentException("'to' is before 'from'");
        if (from.plusDays(31).isBefore(to)) throw new IllegalArgumentException("At most 31 days per request");
        ApiSettings s = api.apiSettings();
        if (s == null || !s.configured()) {
            out.put("state", "NOT_CONFIGURED");
            out.put("message", "Enter the C&S API settings on the Configuration page");
            return out;
        }
        String key = s.code() + "|" + from + "|" + to;
        LocalDate today = LocalDate.now(CandsApiService.IST);
        Duration ttl = to.isBefore(today) ? Duration.ofMinutes(30) : Duration.ofMinutes(3);
        Cached c = cache.get(key);
        if (refresh || c == null || c.at().plus(ttl).isBefore(Instant.now())) {
            try {
                c = new Cached(Instant.now(), fetch(s, from, to));
                cache.put(key, c);
            } catch (Exception e) {
                String why = CandsApiService.describeError(e);
                log.warn("C&S scheme files {} {}..{} failed: {}", s.code(), from, to, why);
                out.put("state", "ERROR");
                out.put("error", why);
                return out;
            }
        }
        Map<LocalDate, Map<String, Long>> eligible = null;
        List<JsonNode> txns = null;
        if (plan.transactions != null) {
            txns = api.rows(from.plusDays(plan.transactions.salesDayOffset), to.plusDays(plan.transactions.salesDayOffset));
            if (txns != null) eligible = eligible(plan.transactions, txns);
        }
        out.put("state", "READY");
        out.put("environment", s.code());
        out.put("fetchedAt", c.at());
        out.put("transactionsState", plan.transactions == null ? "NOT_USED" : eligible == null ? "LOADING" : "READY");
        out.putAll(check(plan, c.rows(), from, to, LocalDateTime.now(CandsApiService.IST), eligible));
        if (txns != null) attachTransactions(plan, out, txns);
        if (bugs != null && eligible != null) {
            try {
                bugs.record(s.code(), out);
            } catch (Exception e) {
                log.warn("Scheme file bugs for {} {}..{} not recorded: {}", s.code(), from, to, e.getMessage());
            }
        }
        return out;
    }

    /** Checks yesterday and today every 15 minutes, so a missing or wrong file is raised as a bug without anyone opening the page. */
    @org.springframework.scheduling.annotation.Scheduled(fixedDelayString = "${platform.scheme-files.bug-check-ms:900000}",
            initialDelayString = "${platform.scheme-files.bug-check-initial-ms:120000}")
    public void scheduledCheck() {
        if (bugs == null) return;
        LocalDate today = LocalDate.now(CandsApiService.IST);
        try {
            schemeFiles(today.minusDays(1), today, false);
        } catch (Exception e) {
            log.warn("Scheduled scheme file check failed: {}", e.getMessage());
        }
    }

    private List<FileRow> fetch(ApiSettings s, LocalDate from, LocalDate to) throws Exception {
        return fetch(api, s, from, to, "FILES");
    }

    /** Scheme files (FILES) or C&S reports (REPORTS) of the dates, as on the C&S screens. */
    static List<FileRow> fetch(CandsApiService api, ApiSettings s, LocalDate from, LocalDate to, String fileFlag) throws Exception {
        List<FileRow> rows = new ArrayList<>();
        for (int page = 0; page < 200; page++) {
            Map<String, Object> req = new LinkedHashMap<>();
            req.put("txnfromDate", from.toString());
            req.put("txntoDate", to.toString());
            req.put("entryType", "FILE_RUN_INFO");
            req.put("file_flag", fileFlag);
            req.put("platFormType", "ACQURING");     // spelled as the C&S screen sends it
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("messageID", PATH);
            body.put("requestType", "LIST");
            body.put("requestObject", req);
            body.put("pageNo", page);
            body.put("pageSize", PAGE_SIZE);
            JsonNode j = api.callCands(s, PATH, body);
            JsonNode ro = j.path("responseObject");
            if (!j.path("success").asBoolean()) {
                if (j.path("totalCount").asInt(-1) == 0 && !ro.path("content").isArray()) break;   // no files
                throw new IllegalStateException("C&S " + fileFlag.toLowerCase(Locale.ROOT) + ": " + j.path("message").asText("success=false"));
            }
            JsonNode content = ro.path("content");
            if (!content.isArray() || content.isEmpty()) break;
            content.forEach(n -> rows.add(new FileRow(t(n, "id"), t(n, "fileName"), t(n, "localTxnDate"), t(n, "fileStatus"),
                    t(n, "fileFlag"), t(n, "fileTime"), t(n, "platFormType"))));
            if (ro.path("last").asBoolean(true)) break;
        }
        // keep only the requested dates, in case the API returns more
        rows.removeIf(r -> r.day() == null || r.day().isBefore(from) || r.day().isAfter(to));
        return rows;
    }

    /** Scheme files of the dates from the shared cache (fetching when needed); for the Reports check. */
    List<FileRow> schemeFileRows(ApiSettings s, LocalDate from, LocalDate to) throws Exception {
        String key = s.code() + "|" + from + "|" + to;
        Cached c = cache.get(key);
        if (c == null || c.at().plus(Duration.ofMinutes(3)).isBefore(Instant.now())) {
            c = new Cached(Instant.now(), fetch(s, from, to));
            cache.put(key, c);
        }
        return c.rows();
    }

    private static String t(JsonNode n, String f) {
        JsonNode v = n.get(f);
        return v == null || v.isNull() ? null : v.asText();
    }

    // ------------------------------------------------------------------------------------------------ checks

    /** Eligible C&S transactions per sales day and fileFlag (the file group, cs001.cs134). */
    static Map<LocalDate, Map<String, Long>> eligible(TransactionRule rule, List<JsonNode> txns) {
        Map<LocalDate, Map<String, Long>> out = new java.util.TreeMap<>();
        for (JsonNode n : txns) {
            String flag = t(n, "fileFlag");
            String sales = t(n, "salesDateTime");
            if (flag == null || flag.isBlank() || sales == null || sales.length() < 10) continue;
            if (!rule.lifeCycleStatus.isEmpty() && !rule.lifeCycleStatus.contains(t(n, "lifeCycleStatus"))) continue;
            if (!rule.txnStatus.isEmpty() && !rule.txnStatus.contains(t(n, "txnStatus"))) continue;
            LocalDate d;
            try {
                d = LocalDate.parse(sales.substring(0, 10));
            } catch (Exception e) {
                continue;
            }
            out.computeIfAbsent(d, k -> new LinkedHashMap<>()).merge(flag, 1L, Long::sum);
        }
        return out;
    }

    /** The C&S transaction fields shown with a file (no card number, BIN, last 4 or customer data). */
    static Map<String, Object> txnView(JsonNode n) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", t(n, "id"));
        m.put("rrn", t(n, "rrn"));
        m.put("arn", t(n, "arn"));
        m.put("sale", t(n, "salesDateTime"));
        JsonNode amt = n.path("txnAmount");
        m.put("amount", amt.isObject() ? (amt.path("value").isMissingNode() ? null : amt.path("value").asDouble()) : amt.isNumber() ? amt.asDouble() : null);
        m.put("currency", amt.isObject() ? t(amt, "code") : t(n, "currencyCodeTxn"));
        m.put("merchantName", t(n, "merchantName"));
        m.put("merchantNumber", t(n, "merchantNumber"));
        m.put("terminalNumber", t(n, "terminalNumber"));
        m.put("scheme", t(n, "schemeCode"));
        m.put("platform", t(n, "platformType"));
        m.put("lifeCycleStatus", t(n, "lifeCycleStatus"));
        m.put("txnStatus", t(n, "txnStatus"));
        return m;
    }

    /**
     * Adds to each planned outgoing file the C&S transactions it should carry: the eligible sales of its file group
     * on the day before (sales day), with their count and total.
     */
    @SuppressWarnings("unchecked")
    static void attachTransactions(Plan plan, Map<String, Object> out, List<JsonNode> txns) {
        if (plan.transactions == null) return;
        Map<String, List<JsonNode>> byDayFlag = new LinkedHashMap<>();
        for (JsonNode n : txns) {
            String flag = t(n, "fileFlag"), sale = t(n, "salesDateTime");
            if (flag == null || sale == null || sale.length() < 10) continue;
            if (!plan.transactions.lifeCycleStatus.isEmpty() && !plan.transactions.lifeCycleStatus.contains(t(n, "lifeCycleStatus"))) continue;
            if (!plan.transactions.txnStatus.isEmpty() && !plan.transactions.txnStatus.contains(t(n, "txnStatus"))) continue;
            byDayFlag.computeIfAbsent(sale.substring(0, 10) + "|" + flag, k -> new ArrayList<>()).add(n);
        }
        Map<String, Item> items = new LinkedHashMap<>();
        plan.expected.forEach(i -> items.put(i.id, i));
        plan.optional.forEach(i -> items.put(i.id, i));
        for (Map<String, Object> v : (List<Map<String, Object>>) out.getOrDefault("files", List.of())) {
            Item item = items.get(String.valueOf(v.get("expectedId")));
            Object gen = v.get("generationDate");
            if (item == null || item.transactionFlag == null || gen == null) continue;
            LocalDate salesDay = LocalDate.parse(String.valueOf(gen)).plusDays(plan.transactions.salesDayOffset);
            List<JsonNode> rows = new ArrayList<>(byDayFlag.getOrDefault(salesDay + "|" + item.transactionFlag, List.of()));
            rows.sort(Comparator.comparing((JsonNode n) -> String.valueOf(t(n, "salesDateTime"))));
            List<Map<String, Object>> views = rows.stream().map(SchemeFilesService::txnView).toList();
            v.put("salesDay", salesDay.toString());
            v.put("transactionGroup", item.transactionFlag);
            v.put("txnCount", views.size());
            v.put("txnAmount", Math.round(views.stream().mapToDouble(x -> x.get("amount") instanceof Number d ? d.doubleValue() : 0).sum() * 100) / 100.0);
            v.put("txns", views);
        }
    }

    static Map<String, Object> check(Plan plan, List<FileRow> files, LocalDate from, LocalDate to, LocalDateTime now) {
        return check(plan, files, from, to, now, null);
    }

    static Map<String, Object> check(Plan plan, List<FileRow> files, LocalDate from, LocalDate to, LocalDateTime now,
                                     Map<LocalDate, Map<String, Long>> eligible) {
        Map<String, Object> out = new LinkedHashMap<>();
        List<Item> known = new ArrayList<>(plan.expected);
        known.addAll(plan.optional);
        Map<String, Item> byId = new LinkedHashMap<>();
        known.forEach(i -> byId.put(i.id, i));

        List<FileRow> sorted = new ArrayList<>(files);
        sorted.sort(Comparator.comparing((FileRow f) -> String.valueOf(f.localTxnDate())).reversed());

        long generated = 0, missing = 0, failedItems = 0, pending = 0, unexpected = 0, incomingAttention = 0, failedFiles = 0;
        List<Map<String, Object>> fileViews = new ArrayList<>();
        Map<FileRow, Item> itemOf = new LinkedHashMap<>();
        Map<FileRow, Boolean> fileOk = new LinkedHashMap<>();
        for (FileRow f : sorted) {
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("id", f.id());
            v.put("generationDate", f.day() == null ? null : f.day().toString());
            v.put("generatedAt", f.localTxnDate());
            v.put("fileName", f.fileName());
            v.put("fileStatus", f.fileStatus());
            v.put("fileFlag", f.fileFlag());
            v.put("fileTime", f.fileTime());
            v.put("direction", f.outgoing() ? "OUTGOING" : "INCOMING");
            List<Map<String, Object>> checks = new ArrayList<>();
            String status;
            if (f.outgoing()) {
                Item item = known.stream().filter(i -> i.matches(f.fileName())).findFirst().orElse(null);
                if (item == null) {
                    status = "UNEXPECTED";
                    unexpected++;
                    checks.add(rule("PLAN", false, "Not in the daily outgoing plan"));
                } else {
                    itemOf.put(f, item);
                    v.put("expectedId", item.id);
                    v.put("expectedName", item.name);
                    checks.add(rule("STATUS", plan.generatedStatus.equals(f.fileStatus()),
                            "Status " + f.fileStatus() + (plan.generatedStatus.equals(f.fileStatus()) ? "" : ", expected " + plan.generatedStatus)));
                    checks.add(rule("FLAG", item.flag.equals(f.fileFlag()),
                            "Flag " + f.fileFlag() + (item.flag.equals(f.fileFlag()) ? "" : ", expected " + item.flag)));
                    checks.add(nameTime(plan.nameTimestamp, f));
                    if (item.companion != null) {
                        Item comp = byId.get(item.companion);
                        String base = base(f.fileName());
                        boolean has = comp != null && files.stream().anyMatch(o -> comp.matches(o.fileName())
                                && base.equals(base(o.fileName())) && java.util.Objects.equals(o.day(), f.day()));
                        checks.add(rule("PAIR", has, has ? "Has its " + ext(comp.pattern) + " pair"
                                : "No " + (comp == null ? item.companion : comp.name) + " with the same name on this day"));
                    }
                    boolean ok = checks.stream().allMatch(r -> Boolean.TRUE.equals(r.get("ok")));
                    status = ok ? "OK" : "FAILED";
                    if (!ok) failedFiles++;
                    fileOk.put(f, ok);
                }
            } else {
                String st = String.valueOf(f.fileStatus()).toUpperCase(Locale.ROOT);
                boolean attention = st.contains("NOT_PROCESSED") || st.contains("FAIL");
                status = attention ? "ATTENTION" : "INFO";
                if (attention) incomingAttention++;
            }
            v.put("status", status);
            v.put("checks", checks);
            fileViews.add(v);
        }

        List<Map<String, Object>> days = new ArrayList<>();
        for (LocalDate d = to; !d.isBefore(from); d = d.minusDays(1)) {
            final LocalDate day = d;
            List<Map<String, Object>> items = new ArrayList<>();
            LocalDate salesDay = plan.transactions == null ? null : day.plusDays(plan.transactions.salesDayOffset);
            Map<String, Long> sales = eligible == null || salesDay == null ? null : eligible.getOrDefault(salesDay, Map.of());
            for (Item item : known) {
                boolean isExpected = plan.expected.contains(item);
                List<FileRow> hits = itemOf.entrySet().stream()
                        .filter(e -> e.getValue() == item && day.equals(e.getKey().day())).map(Map.Entry::getKey).toList();
                if (!isExpected && hits.isEmpty()) continue;
                Long txns = sales == null || item.transactionFlag == null ? null : sales.getOrDefault(item.transactionFlag, 0L);
                boolean onlyWithTxns = "WHEN_TRANSACTIONS".equals(item.when);
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", item.id);
                m.put("name", item.name);
                m.put("expected", isExpected && item.scheduled(day) && (!onlyWithTxns || txns == null || txns > 0));
                m.put("files", hits.stream().map(FileRow::fileName).toList());
                m.put("runs", hits.size());
                m.put("transactions", txns);
                if (salesDay != null) m.put("salesDay", salesDay.toString());
                String st;
                if (hits.isEmpty()) {
                    if (!item.scheduled(day)) st = "NOT_SCHEDULED";
                    else if (onlyWithTxns && txns != null && txns == 0) st = "NOT_NEEDED";
                    else if (day.equals(now.toLocalDate())) { st = "PENDING"; pending++; }
                    // a file needed only when there were sales cannot be judged until the sales are read
                    else if (onlyWithTxns && plan.transactions != null && eligible == null) st = "CHECKING";
                    else { st = "MISSING"; missing++; }
                } else if (hits.stream().allMatch(h -> Boolean.TRUE.equals(fileOk.get(h)))) {
                    st = "GENERATED";
                    if (isExpected) generated++;
                } else {
                    st = "FAILED";
                    failedItems++;
                }
                m.put("status", st);
                if (item.note != null && !"GENERATED".equals(st)) m.put("note", item.note);
                if (eligible != null) {
                    Map<String, Object> defect = defect(item, st, txns, salesDay, hits, fileOk, fileViews);
                    if (defect != null) m.put("defect", defect);
                }
                items.add(m);
            }
            Map<String, Object> dv = new LinkedHashMap<>();
            dv.put("date", day.toString());
            dv.put("weekday", day.getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.ENGLISH));
            dv.put("items", items);
            dv.put("unexpected", fileViews.stream().filter(f -> "UNEXPECTED".equals(f.get("status")) && day.toString().equals(f.get("generationDate"))).count());
            dv.put("incoming", files.stream().filter(f -> !f.outgoing() && day.equals(f.day())).count());
            if (salesDay != null) dv.put("salesDay", salesDay.toString());
            if (sales != null) {
                // file groups with eligible sales that no planned file covers (e.g. on-us groups) – shown, not judged
                Map<String, Long> other = new java.util.TreeMap<>();
                sales.forEach((flag, n) -> {
                    if (known.stream().noneMatch(i -> flag.equals(i.transactionFlag))) other.put(flag, n);
                });
                dv.put("otherGroups", other);
            }
            days.add(dv);
        }

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("files", files.size());
        summary.put("outgoingFiles", files.stream().filter(FileRow::outgoing).count());
        summary.put("incomingFiles", files.stream().filter(f -> !f.outgoing()).count());
        summary.put("generated", generated);
        summary.put("missing", missing);
        summary.put("failed", failedItems);
        summary.put("failedFiles", failedFiles);
        summary.put("pending", pending);
        summary.put("unexpected", unexpected);
        summary.put("incomingAttention", incomingAttention);

        List<Map<String, Object>> planView = new ArrayList<>();
        for (Item i : known) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", i.id);
            m.put("name", i.name);
            m.put("flag", i.flag);
            m.put("pattern", i.pattern);
            m.put("daily", plan.expected.contains(i));
            m.put("days", i.days);
            m.put("when", i.when);
            m.put("transactionFlag", i.transactionFlag);
            m.put("note", i.note);
            planView.add(m);
        }
        out.put("source", plan.source);
        if (plan.transactions != null) out.put("transactionRule", Map.of("salesDayOffset", plan.transactions.salesDayOffset,
                "lifeCycleStatus", plan.transactions.lifeCycleStatus, "txnStatus", plan.transactions.txnStatus));
        out.put("summary", summary);
        out.put("days", days);
        out.put("files", fileViews);
        out.put("plan", planView);
        return out;
    }

    /**
     * The bug a day's planned file shows against the C&S sales of the day before, or null: not generated although
     * it was due (with the sales it should carry), generated with a failed check, or a sales-only file generated
     * although C&S had no eligible sales that day. Judged only when the sales were read.
     */
    static Map<String, Object> defect(Item item, String status, Long txns, LocalDate salesDay, List<FileRow> hits,
                                      Map<FileRow, Boolean> fileOk, List<Map<String, Object>> fileViews) {
        String sales = txns == null ? "?" : String.valueOf(txns);
        String salesText = txns == null ? "" : txns + " eligible C&S sale" + (txns == 1 ? "" : "s") + " on " + salesDay;
        Map<String, Object> d = new LinkedHashMap<>();
        switch (status) {
            case "MISSING" -> {
                d.put("rule", "SF-MISSING");
                d.put("field", "Outgoing file");
                d.put("expected", item.name + (txns == null ? " (daily)" : " carrying " + sales + " sales of " + salesDay));
                d.put("actual", "Not generated");
                d.put("reason", item.name + " was not generated" + (txns == null || txns == 0 ? "" : " although there were " + salesText));
            }
            case "FAILED" -> {
                List<String> why = new ArrayList<>();
                for (Map<String, Object> v : fileViews) {
                    if (hits.stream().noneMatch(h -> java.util.Objects.equals(h.id(), v.get("id")))) continue;
                    @SuppressWarnings("unchecked") List<Map<String, Object>> checks = (List<Map<String, Object>>) v.get("checks");
                    checks.stream().filter(c -> !Boolean.TRUE.equals(c.get("ok"))).forEach(c -> why.add(v.get("fileName") + ": " + c.get("detail")));
                }
                d.put("rule", "SF-CHECK-FAILED");
                d.put("field", "File checks");
                d.put("expected", "Status, flag, time in name and pair all correct");
                d.put("actual", String.join("; ", why));
                d.put("reason", item.name + " failed its checks: " + String.join("; ", why));
            }
            case "GENERATED" -> {
                if (!"WHEN_TRANSACTIONS".equals(item.when) || txns == null || txns > 0) return null;
                d.put("rule", "SF-COUNT");
                d.put("field", "Transaction count");
                d.put("expected", "No file: 0 eligible C&S sales on " + salesDay);
                d.put("actual", hits.size() + " file" + (hits.size() == 1 ? "" : "s") + " generated");
                d.put("reason", item.name + " was generated although C&S had no eligible sales on " + salesDay);
            }
            default -> {
                return null;
            }
        }
        d.put("transactions", txns);
        d.put("salesDay", salesDay == null ? null : salesDay.toString());
        d.put("files", hits.stream().map(FileRow::fileName).toList());
        return d;
    }

    /** 2636209_31… → 2026 day 362 09:31 must equal the generation time (and the File Time column). */
    static Map<String, Object> nameTime(NameTimestamp ts, FileRow f) {
        if (ts == null) return rule("NAME_TIME", true, "Not checked");
        Matcher m = Pattern.compile(ts.regex).matcher(String.valueOf(f.fileName()));
        LocalDateTime at = f.at();
        if (!m.find() || at == null) return rule("NAME_TIME", false, "No time in the file name or no generation time");
        LocalDateTime named;
        try {
            named = LocalDateTime.parse(m.group(1), DateTimeFormatter.ofPattern(ts.format.replace("yy", "uu"), Locale.ENGLISH));
        } catch (Exception e) {
            return rule("NAME_TIME", false, "File name time '" + m.group(1) + "' is not " + ts.format);
        }
        long diff = Math.abs(Duration.between(named, at.withSecond(0).withNano(0)).toMinutes());
        boolean timeOk = f.fileTime() == null || f.fileTime().equals(String.format("%02d_%02d", at.getHour(), at.getMinute()))
                || f.fileTime().equals(String.format("%02d_%02d", named.getHour(), named.getMinute()));
        boolean ok = diff <= ts.toleranceMinutes && timeOk;
        return rule("NAME_TIME", ok, ok ? "Name time " + named.toLocalTime() + " = generated " + at.toLocalTime().withNano(0)
                : "Name says " + named + ", generated " + at.withNano(0) + ", File Time " + f.fileTime());
    }

    private static String base(String name) {
        int dot = name == null ? -1 : name.lastIndexOf('.');
        return dot < 0 ? String.valueOf(name) : name.substring(0, dot);
    }

    private static String ext(String pattern) {
        Matcher m = Pattern.compile("\\\\\\.(\\w+)\\$?$").matcher(pattern);
        return m.find() ? "." + m.group(1) : "companion";
    }

    private static Map<String, Object> rule(String rule, boolean ok, String detail) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("rule", rule);
        m.put("ok", ok);
        m.put("detail", detail);
        return m;
    }
}
