package com.fintech.qa.csa.candsapi;

import com.fintech.qa.csa.candsapi.SchemeFilesService.FileRow;
import com.fintech.qa.csa.configuration.EnvironmentService.ApiSettings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * C&S Transactions → Reports, read-only through POST /api/clearing/getallfiles with file_flag REPORTS.
 * No report schedule is assumed: a report type counts as daily when the C&S history shows it on (nearly) every day.
 * Checks: status, date / time in the file name = generation time, MC / Visa outgoing reports only with an outgoing file.
 */
@Service
public class ReportsService {

    private static final Logger log = LoggerFactory.getLogger(ReportsService.class);
    static final String OK_STATUS = "Successfully Processed";
    /** Days of history read before 'from' to learn which reports are daily. */
    static final int LEARN_DAYS = 14;
    /** Share of the history days a report must appear on to count as daily. */
    static final double DAILY_SHARE = 0.8;

    // Name styles seen on the C&S Reports screen (2026-12-28):
    //   MerchantSettlement_28122026_093309.csv, VISA_OUTGOING_SUMMARY_28122026_093119345.csv
    private static final Pattern DMY = Pattern.compile("^(.+?)_(\\d{8})_(\\d{6})\\d*\\.[A-Za-z0-9]+$");
    //   26362_09_32_EOD_OUTGOING_REPORT.csv  (yyDDD_HH_mm_TYPE)
    //   TC_JV_MC_INTL_221226.csv, TC_MC_INTL_221226.txt  (TYPE_ddMMyy, no time)
    private static final Pattern DMY6 = Pattern.compile("^(.+?)_(\\d{6})\\.[A-Za-z0-9]+$");
    private static final Pattern YD = Pattern.compile("^(\\d{5})_(\\d{2})_(\\d{2})_(.+?)\\.[A-Za-z0-9]+$");

    /** Outgoing reports that go with an outgoing scheme file of the same day (by report name and file flag). */
    static final Map<String, String> OUTGOING_LINK = Map.of(
            "MC_OUTGOING_SUMMARY", "OUTGOING_MC", "MC_OUTGOING_DETAIL", "OUTGOING_MC",
            "VISA_OUTGOING_SUMMARY", "OUTGOING_VISA", "VISA_OUTGOING_DETAIL", "OUTGOING_VISA");

    private record Cached(Instant at, List<FileRow> reports, List<FileRow> files) {}

    private final CandsApiService api;
    private final SchemeFilesService schemeFiles;
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    public ReportsService(CandsApiService api, SchemeFilesService schemeFiles) {
        this.api = api;
        this.schemeFiles = schemeFiles;
    }

    public Map<String, Object> reports(LocalDate from, LocalDate to, boolean refresh) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (to.isBefore(from)) throw new IllegalArgumentException("'to' is before 'from'");
        if (from.plusDays(31).isBefore(to)) throw new IllegalArgumentException("At most 31 days per request");
        ApiSettings s = api.apiSettings();
        if (s == null || !s.configured()) {
            out.put("state", "NOT_CONFIGURED");
            out.put("message", "Enter the C&S API settings on the Configuration page");
            return out;
        }
        LocalDate learnFrom = from.minusDays(LEARN_DAYS);
        String key = s.code() + "|" + from + "|" + to;
        LocalDate today = LocalDate.now(CandsApiService.IST);
        Duration ttl = to.isBefore(today) ? Duration.ofMinutes(30) : Duration.ofMinutes(3);
        Cached c = cache.get(key);
        if (refresh || c == null || c.at().plus(ttl).isBefore(Instant.now())) {
            try {
                c = new Cached(Instant.now(), SchemeFilesService.fetch(api, s, learnFrom, to, "REPORTS"),
                        schemeFiles.schemeFileRows(s, from, to));
                cache.put(key, c);
            } catch (Exception e) {
                String why = CandsApiService.describeError(e);
                log.warn("C&S reports {} {}..{} failed: {}", s.code(), from, to, why);
                out.put("state", "ERROR");
                out.put("error", why);
                return out;
            }
        }
        out.put("state", "READY");
        out.put("environment", s.code());
        out.put("fetchedAt", c.at());
        Map<String, Object> sf;
        try {
            sf = schemeFiles.schemeFiles(from, to, false);
        } catch (RuntimeException e) {
            sf = Map.of();
        }
        out.putAll(check(c.reports(), c.files(), from, to, LocalDateTime.now(CandsApiService.IST), outgoingSales(sf)));
        attachTransactions(out, sf);
        return out;
    }

    /**
     * Adds to each Mastercard / Visa report the C&S transactions of the outgoing file(s) it reports on: the same-day
     * Visa .txt, or the Mastercard .ipm files (international and domestic off-us), as the Scheme Files check found them.
     */
    @SuppressWarnings("unchecked")
    static void attachTransactions(Map<String, Object> out, Map<String, Object> sf) {
        Map<String, List<Map<String, Object>>> byDayFlag = new LinkedHashMap<>();
        Map<String, List<String>> sourceFiles = new LinkedHashMap<>();
        for (Map<String, Object> f : (List<Map<String, Object>>) sf.getOrDefault("files", List.of())) {
            String id = String.valueOf(f.get("expectedId"));
            if (!(f.get("txns") instanceof List<?> t) || !(id.equals("VISA-TXT") || id.startsWith("MC-") && id.endsWith("-IPM"))) continue;
            String key = f.get("generationDate") + "|" + f.get("fileFlag");
            byDayFlag.computeIfAbsent(key, k -> new ArrayList<>()).addAll((List<Map<String, Object>>) t);
            sourceFiles.computeIfAbsent(key, k -> new ArrayList<>()).add(String.valueOf(f.get("fileName")));
        }
        for (Map<String, Object> v : (List<Map<String, Object>>) out.getOrDefault("files", List.of())) {
            String link = OUTGOING_LINK.get(String.valueOf(v.get("reportType")));
            if (link == null) continue;
            String key = v.get("generationDate") + "|" + link;
            List<Map<String, Object>> t = byDayFlag.get(key);
            if (t == null) continue;
            v.put("outgoingFiles", sourceFiles.get(key));
            v.put("txnCount", t.size());
            v.put("txnAmount", Math.round(t.stream().mapToDouble(x -> x.get("amount") instanceof Number d ? d.doubleValue() : 0).sum() * 100) / 100.0);
            v.put("txns", t);
        }
    }

    /** Sales carried by the outgoing files per day (OUTGOING_MC / OUTGOING_VISA), from the Scheme Files check; null if not known yet. */
    @SuppressWarnings("unchecked")
    private Map<LocalDate, Map<String, Long>> outgoingSales(Map<String, Object> sf) {
        try {
            if (!"READY".equals(sf.get("transactionsState"))) return null;
            Map<LocalDate, Map<String, Long>> out = new TreeMap<>();
            for (Map<String, Object> day : (List<Map<String, Object>>) sf.getOrDefault("days", List.of())) {
                Map<String, Long> m = new LinkedHashMap<>();
                for (Map<String, Object> it : (List<Map<String, Object>>) day.getOrDefault("items", List.of())) {
                    if (!(it.get("transactions") instanceof Number n)) continue;
                    String id = String.valueOf(it.get("id"));
                    String flag = id.startsWith("VISA") ? "OUTGOING_VISA" : id.startsWith("MC") && id.endsWith("IPM") ? "OUTGOING_MC" : null;
                    if (flag != null) m.merge(flag, n.longValue(), Long::sum);
                }
                out.put(LocalDate.parse(String.valueOf(day.get("date"))), m);
            }
            return out;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Report type and the date / time written in its name. */
    record Named(String type, LocalDate date, LocalTime time) {}

    static Named parse(String name) {
        if (name == null) return new Named("", null, null);
        Matcher m = DMY.matcher(name);
        if (m.matches()) {
            LocalDate d = null;
            LocalTime t = null;
            try {
                d = LocalDate.parse(m.group(2), DateTimeFormatter.ofPattern("ddMMuuuu"));
                t = LocalTime.parse(m.group(3), DateTimeFormatter.ofPattern("HHmmss"));
            } catch (Exception ignored) {
                // left null: reported by the NAME_TIME check
            }
            return new Named(m.group(1), d, t);
        }
        m = YD.matcher(name);
        if (m.matches()) {
            LocalDate d = null;
            LocalTime t = null;
            try {
                d = LocalDate.ofYearDay(2000 + Integer.parseInt(m.group(1).substring(0, 2)), Integer.parseInt(m.group(1).substring(2)));
                t = LocalTime.of(Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3)));
            } catch (Exception ignored) {
                // left null
            }
            return new Named(m.group(4), d, t);
        }
        m = DMY6.matcher(name);
        if (m.matches()) {
            LocalDate d = null;
            try {
                d = LocalDate.parse(m.group(2), DateTimeFormatter.ofPattern("ddMMuu"));
            } catch (Exception ignored) {
                // left null
            }
            return new Named(m.group(1), d, null);
        }
        int dot = name.lastIndexOf('.');
        return new Named(dot > 0 ? name.substring(0, dot) : name, null, null);
    }

    static Map<String, Object> check(List<FileRow> reports, List<FileRow> files, LocalDate from, LocalDate to, LocalDateTime now) {
        return check(reports, files, from, to, now, null);
    }

    /**
     * @param outgoingSales per generation day and outgoing file flag, the eligible sales the file carried (from the Scheme
     *                      Files check); an MC / Visa outgoing report is expected only when that file carried sales. May be null.
     */
    static Map<String, Object> check(List<FileRow> reports, List<FileRow> files, LocalDate from, LocalDate to, LocalDateTime now,
                                     Map<LocalDate, Map<String, Long>> outgoingSales) {
        LocalDate today = now.toLocalDate();
        // type -> days seen (learning window and the range)
        Map<String, Set<LocalDate>> seen = new TreeMap<>();
        for (FileRow r : reports) {
            if (r.day() == null) continue;
            seen.computeIfAbsent(parse(r.fileName()).type(), k -> new TreeSet<>()).add(r.day());
        }
        LocalDate learnFrom = from.minusDays(LEARN_DAYS);
        LocalDate lastFull = to.isBefore(today) ? to : today.minusDays(1);
        long historyDays = Math.max(0, java.time.temporal.ChronoUnit.DAYS.between(learnFrom, lastFull) + 1);
        Map<String, Boolean> daily = new LinkedHashMap<>();
        seen.forEach((type, days) -> {
            long n = days.stream().filter(d -> !d.isAfter(lastFull)).count();
            daily.put(type, historyDays >= 5 && n >= DAILY_SHARE * historyDays);
        });
        // outgoing files per day and flag
        Map<LocalDate, Set<String>> outFlags = new TreeMap<>();
        for (FileRow f : files) if (f.outgoing() && f.day() != null) outFlags.computeIfAbsent(f.day(), k -> new TreeSet<>()).add(f.fileFlag());

        List<Map<String, Object>> views = new ArrayList<>();
        long failed = 0;
        Map<LocalDate, Map<String, List<FileRow>>> byDay = new TreeMap<>();
        List<FileRow> inRange = reports.stream().filter(r -> r.day() != null && !r.day().isBefore(from) && !r.day().isAfter(to))
                .sorted(Comparator.comparing((FileRow r) -> String.valueOf(r.localTxnDate())).reversed()).toList();
        for (FileRow r : inRange) {
            Named n = parse(r.fileName());
            byDay.computeIfAbsent(r.day(), k -> new LinkedHashMap<>()).computeIfAbsent(n.type(), k -> new ArrayList<>()).add(r);
            List<Map<String, Object>> checks = new ArrayList<>();
            boolean statusOk = OK_STATUS.equalsIgnoreCase(String.valueOf(r.fileStatus()).trim());
            checks.add(rule("STATUS", statusOk, "Status " + r.fileStatus() + (statusOk ? "" : ", expected " + OK_STATUS)));
            checks.add(nameTime(n, r));
            String link = OUTGOING_LINK.get(n.type());
            if (link != null) {
                boolean has = outFlags.getOrDefault(r.day(), Set.of()).contains(link);
                checks.add(rule("OUTGOING_FILE", has, has ? "Outgoing " + link + " file generated the same day"
                        : "No " + link + " outgoing file on " + r.day()));
            }
            boolean ok = checks.stream().filter(x -> !Boolean.TRUE.equals(x.get("info"))).allMatch(x -> Boolean.TRUE.equals(x.get("ok")));
            if (!ok) failed++;
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("id", r.id());
            v.put("generationDate", r.day().toString());
            v.put("generatedAt", r.localTxnDate());
            v.put("fileName", r.fileName());
            v.put("fileFlag", r.fileFlag());
            v.put("reportType", n.type());
            v.put("fileStatus", r.fileStatus());
            v.put("fileTime", r.fileTime());
            v.put("status", ok ? "OK" : "FAILED");
            v.put("checks", checks);
            views.add(v);
        }

        long missing = 0, pending = 0, notNeeded = 0, regenerated = 0;
        List<Map<String, Object>> days = new ArrayList<>();
        Set<String> types = new TreeSet<>();
        byDay.values().forEach(m -> types.addAll(m.keySet()));
        daily.forEach((t, d) -> { if (d) types.add(t); });
        for (LocalDate d = to; !d.isBefore(from); d = d.minusDays(1)) {
            Map<String, List<FileRow>> got = byDay.getOrDefault(d, Map.of());
            Map<String, Object> cells = new LinkedHashMap<>();
            for (String t : types) {
                List<FileRow> hits = got.getOrDefault(t, List.of());
                String link = OUTGOING_LINK.get(t);
                Long sales = link == null || outgoingSales == null ? null : outgoingSales.getOrDefault(d, Map.of()).get(link);
                boolean expected = link != null
                        ? outFlags.getOrDefault(d, Set.of()).contains(link) && (sales == null || sales > 0)
                        : Boolean.TRUE.equals(daily.get(t));
                String st;
                if (!hits.isEmpty()) {
                    st = hits.size() > 1 ? "REGENERATED" : "GENERATED";
                    if (hits.size() > 1) regenerated++;
                } else if (!expected) {
                    st = link != null ? "NOT_NEEDED" : "NOT_DAILY";
                    if (link != null) notNeeded++;
                } else if (d.equals(today)) {
                    st = "PENDING";
                    pending++;
                } else {
                    st = "MISSING";
                    missing++;
                }
                Map<String, Object> cell = new LinkedHashMap<>();
                cell.put("status", st);
                cell.put("runs", hits.size());
                cell.put("files", hits.stream().map(FileRow::fileName).toList());
                cells.put(t, cell);
            }
            Map<String, Object> dv = new LinkedHashMap<>();
            dv.put("date", d.toString());
            dv.put("weekday", d.getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.ENGLISH));
            dv.put("reports", got.values().stream().mapToInt(List::size).sum());
            dv.put("cells", cells);
            days.add(dv);
        }
        List<Map<String, Object>> typeViews = new ArrayList<>();
        for (String t : types) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("type", t);
            m.put("daily", Boolean.TRUE.equals(daily.get(t)));
            m.put("withOutgoingFile", OUTGOING_LINK.get(t));
            m.put("daysSeen", seen.getOrDefault(t, Set.of()).stream().filter(x -> !x.isAfter(lastFull)).count());
            typeViews.add(m);
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("reports", views.size());
        summary.put("types", types.size());
        summary.put("dailyTypes", daily.values().stream().filter(Boolean::booleanValue).count());
        summary.put("failed", failed);
        summary.put("missing", missing);
        summary.put("pending", pending);
        summary.put("regenerated", regenerated);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("historyDays", historyDays);
        out.put("summary", summary);
        out.put("types", typeViews);
        out.put("days", days);
        out.put("files", views);
        return out;
    }

    static Map<String, Object> nameTime(Named n, FileRow r) {
        LocalDateTime at = r.at();
        if (n.date() != null && n.time() == null && at != null) {
            // date-only names (TC_JV_MC_INTL_221226) carry the business date they cover, which can be earlier: shown, not failed
            boolean same = n.date().equals(at.toLocalDate());
            Map<String, Object> m = rule("NAME_TIME", same, same ? "For business date " + n.date() + ", generated the same day"
                    : "For business date " + n.date() + ", generated " + at.toLocalDate() + " (" + java.time.temporal.ChronoUnit.DAYS.between(n.date(), at.toLocalDate()) + " days later)");
            m.put("info", true);
            return m;
        }
        if (n.date() == null || n.time() == null || at == null) return rule("NAME_TIME", false, "No date / time in the report name");
        LocalDateTime named = LocalDateTime.of(n.date(), n.time());
        long diff = Math.abs(Duration.between(named.withSecond(0), at.withSecond(0).withNano(0)).toMinutes());
        boolean ok = n.date().equals(at.toLocalDate()) && diff <= 1;
        return rule("NAME_TIME", ok, ok ? "Name " + named.toLocalDate() + " " + n.time() + " = generated " + at.toLocalTime().withNano(0)
                : "Name says " + named + ", generated " + at.withNano(0));
    }

    private static Map<String, Object> rule(String rule, boolean ok, String detail) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("rule", rule);
        m.put("ok", ok);
        m.put("detail", detail);
        return m;
    }
}
