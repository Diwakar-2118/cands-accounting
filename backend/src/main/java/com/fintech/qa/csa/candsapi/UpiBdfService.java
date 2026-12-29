package com.fintech.qa.csa.candsapi;

import com.fasterxml.jackson.databind.JsonNode;
import com.fintech.qa.csa.configuration.EnvironmentService.ApiSettings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * C&S Utilities → UPI Processing Summary BDF, read-only through POST /api/upi-summary-bdf/getall: one row per processed
 * UPI merchant payout report, with whether its BDF was generated. Checks: BDF generated, processed on the file date,
 * the same report processed more than once (copies such as "… 1.csv", "… 2.csv"), and the report date in the file name.
 */
@Service
public class UpiBdfService {

    private static final Logger log = LoggerFactory.getLogger(UpiBdfService.class);
    private static final String PATH = "/api/upi-summary-bdf/getall";
    private static final int PAGE_SIZE = 100;
    /** 560552-Merchant_Payout_Report_3201_STID_8401_22-December-2026_10.53 1.csv → 22-December-2026 */
    private static final Pattern NAME_DATE = Pattern.compile("_(\\d{1,2}-[A-Za-z]+-\\d{4})_");
    /** "… 1.csv" – a numbered copy of the same report */
    private static final Pattern COPY = Pattern.compile("^(.*?)(?: (\\d+))?(\\.[A-Za-z0-9]+)$");
    private static final List<DateTimeFormatter> NAME_FORMATS = List.of(
            DateTimeFormatter.ofPattern("d-MMMM-uuuu", Locale.ENGLISH), DateTimeFormatter.ofPattern("d-MMM-uuuu", Locale.ENGLISH));

    public record BdfRow(String id, String fileName, String fileDate, String fileProcessedDateTime, Boolean isBdfGenerated) {}

    private record Cached(Instant at, List<BdfRow> rows) {}

    private final CandsApiService api;
    private volatile Cached cache;
    private volatile String cacheEnv;

    public UpiBdfService(CandsApiService api) {
        this.api = api;
    }

    public Map<String, Object> files(LocalDate from, LocalDate to, boolean refresh) {
        Map<String, Object> out = new LinkedHashMap<>();
        ApiSettings s = api.apiSettings();
        if (s == null || !s.configured()) {
            out.put("state", "NOT_CONFIGURED");
            out.put("message", "Enter the C&S API settings on the Configuration page");
            return out;
        }
        Cached c = cache;
        if (refresh || c == null || !s.code().equals(cacheEnv) || c.at().plus(Duration.ofMinutes(5)).isBefore(Instant.now())) {
            try {
                c = new Cached(Instant.now(), fetch(s));
                cache = c;
                cacheEnv = s.code();
            } catch (Exception e) {
                String why = CandsApiService.describeError(e);
                log.warn("C&S UPI processing summary BDF ({}) failed: {}", s.code(), why);
                out.put("state", "ERROR");
                out.put("error", why);
                return out;
            }
        }
        out.put("state", "READY");
        out.put("environment", s.code());
        out.put("fetchedAt", c.at());
        out.putAll(check(c.rows(), from, to));
        return out;
    }

    private List<BdfRow> fetch(ApiSettings s) throws Exception {
        List<BdfRow> rows = new ArrayList<>();
        for (int page = 0; page < 200; page++) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("messageID", PATH);
            body.put("requestType", "LIST");
            body.put("searchQuery", Map.of());
            body.put("pageNo", page);
            body.put("pageSize", PAGE_SIZE);
            body.put("sortField", "fileProcessedDateTime");
            body.put("sortOrder", "DESC");
            JsonNode j = api.callCands(s, PATH, body);
            JsonNode ro = j.path("responseObject");
            if (!j.path("success").asBoolean()) {
                if (j.path("totalCount").asInt(-1) == 0 && !ro.path("content").isArray()) break;
                throw new IllegalStateException("C&S UPI summary BDF: " + j.path("message").asText("success=false"));
            }
            JsonNode content = ro.path("content");
            if (!content.isArray() || content.isEmpty()) break;
            content.forEach(n -> rows.add(new BdfRow(t(n, "id"), t(n, "fileName"), t(n, "fileDate"), t(n, "fileProcessedDateTime"),
                    n.hasNonNull("isBdfGenerated") ? n.get("isBdfGenerated").asBoolean() : null)));
            if (ro.path("last").asBoolean(true)) break;
        }
        return rows;
    }

    private static String t(JsonNode n, String f) {
        JsonNode v = n.get(f);
        return v == null || v.isNull() ? null : v.asText();
    }

    static Map<String, Object> check(List<BdfRow> all, LocalDate from, LocalDate to) {
        // copies are counted over everything read, so a copy outside the dates still shows
        Map<String, Integer> times = new HashMap<>();
        for (BdfRow r : all) times.merge(base(r.fileName()), 1, Integer::sum);

        List<Map<String, Object>> files = new ArrayList<>();
        long generated = 0, notGenerated = 0, dateMismatch = 0, repeated = 0;
        Map<String, long[]> perDay = new java.util.TreeMap<>(java.util.Comparator.reverseOrder());
        for (BdfRow r : all) {
            LocalDate fileDate = date(r.fileDate());
            if (from != null && (fileDate == null || fileDate.isBefore(from))) continue;
            if (to != null && (fileDate == null || fileDate.isAfter(to))) continue;
            List<Map<String, Object>> checks = new ArrayList<>();
            boolean bdf = Boolean.TRUE.equals(r.isBdfGenerated());
            checks.add(rule("BDF_GENERATED", bdf, bdf ? "BDF generated" : "BDF not generated"));
            LocalDate processed = r.fileProcessedDateTime() == null || r.fileProcessedDateTime().length() < 10 ? null
                    : date(r.fileProcessedDateTime().substring(0, 10));
            boolean sameDay = fileDate != null && fileDate.equals(processed);
            checks.add(rule("PROCESSED_ON_FILE_DATE", sameDay, sameDay ? "Processed on the file date"
                    : "File date " + r.fileDate() + ", processed " + r.fileProcessedDateTime()));
            int n = times.getOrDefault(base(r.fileName()), 1);
            checks.add(rule("ONCE", n == 1, n == 1 ? "Processed once" : "Same report processed " + n + " times (numbered copies)"));

            LocalDate named = nameDate(r.fileName());
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("id", r.id());
            v.put("fileName", r.fileName());
            v.put("fileDate", r.fileDate());
            v.put("fileProcessedDateTime", r.fileProcessedDateTime());
            v.put("isBdfGenerated", r.isBdfGenerated());
            v.put("reportDate", named == null ? null : named.toString());
            v.put("daysAfterReportDate", named == null || fileDate == null ? null : ChronoUnit.DAYS.between(named, fileDate));
            v.put("copy", copyNumber(r.fileName()));
            v.put("timesProcessed", n);
            String status = !bdf ? "NOT_GENERATED" : !sameDay ? "FAILED" : n > 1 ? "REPEATED" : "OK";
            v.put("status", status);
            v.put("checks", checks);
            files.add(v);

            if (bdf) generated++; else notGenerated++;
            if (!sameDay) dateMismatch++;
            if (n > 1) repeated++;
            long[] d = perDay.computeIfAbsent(String.valueOf(r.fileDate()), k -> new long[3]);
            d[0]++;
            if (bdf) d[1]++;
            if (n > 1) d[2]++;
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("files", files.size());
        summary.put("bdfGenerated", generated);
        summary.put("bdfNotGenerated", notGenerated);
        summary.put("processedOtherDay", dateMismatch);
        summary.put("repeated", repeated);
        summary.put("totalRead", all.size());
        List<Map<String, Object>> days = new ArrayList<>();
        perDay.forEach((d, c) -> days.add(Map.of("fileDate", d, "files", c[0], "bdfGenerated", c[1], "repeated", c[2])));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("summary", summary);
        out.put("days", days);
        out.put("files", files);
        return out;
    }

    /** File name without a trailing copy number: "… 10.53 1.csv" and "… 10.53 2.csv" → "… 10.53.csv". */
    static String base(String name) {
        if (name == null) return "";
        Matcher m = COPY.matcher(name.trim());
        return m.matches() ? m.group(1) + m.group(3) : name.trim();
    }

    static Integer copyNumber(String name) {
        if (name == null) return null;
        Matcher m = COPY.matcher(name.trim());
        return m.matches() && m.group(2) != null ? Integer.valueOf(m.group(2)) : null;
    }

    static LocalDate nameDate(String name) {
        if (name == null) return null;
        Matcher m = NAME_DATE.matcher(name);
        if (!m.find()) return null;
        for (DateTimeFormatter f : NAME_FORMATS) {
            try {
                return LocalDate.parse(m.group(1), f);
            } catch (Exception ignored) {
                // try the next format
            }
        }
        return null;
    }

    private static LocalDate date(String s) {
        try {
            return s == null ? null : LocalDate.parse(s);
        } catch (Exception e) {
            return null;
        }
    }

    private static Map<String, Object> rule(String rule, boolean ok, String detail) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("rule", rule);
        m.put("ok", ok);
        m.put("detail", detail);
        return m;
    }
}
