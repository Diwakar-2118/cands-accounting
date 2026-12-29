package com.fintech.qa.csa.candsapi;

import com.fasterxml.jackson.databind.JsonNode;
import com.fintech.qa.csa.candsapi.SchemeFilesService.FileRow;
import com.fintech.qa.csa.configuration.EnvironmentService.ApiSettings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * C&S Transactions → Payment Files, read-only through POST /api/clearing/getallfiles with file_flag PAYMENT_FILES.
 * <p>
 * File kinds (names seen 2026-12-22 .. 28):
 * <ul>
 *   <li>PaymentFile-&lt;MID&gt;-&lt;C|D&gt;-yyyy-MM-dd_HH-mm-ss – made every 15 minutes: carries the merchant's
 *       transactions whose payout was released up to the file time and not in an earlier file (on the first bank
 *       day after a weekend / holiday this includes the releases of those days).</li>
 *   <li>payadv-&lt;MID&gt;-TXN1POST&lt;CREDIT|DEBIT&gt;-… – payment advice: carries the merchant's sales of the
 *       previous day (D-1); on a bank day, of all days since the previous bank day.</li>
 *   <li>ddMMyy_GEFU.txt, PAYMENT_REPORT_YESBANK_TOUCANS_ddMMyyyy.csv, SMART_PAY_BDF&lt;yyMMddHHmm&gt;….csv and
 *       SMART_PAY_BDF_SUMMARY_&lt;yyMMddHHmm&gt;….csv – one set each bank day (around 09:31), none on a bank
 *       holiday (cands/bank-holidays.yml: Sundays, 2nd / 4th Saturdays, listed holidays).</li>
 *   <li>TOUCAN_SWITCH_BDF_SUMMARY_… and incoming …Merchant_Payout_Report… files – listed and checked for status / name.</li>
 * </ul>
 * The rules are the ones the user stated (2026-12-28) and observed on the UAT data; the file contents are not read.
 */
@Service
public class PaymentFilesService {

    private static final Logger log = LoggerFactory.getLogger(PaymentFilesService.class);
    static final String OK_STATUS = "OUTGOINGFILE_GENERATED_SUCCESSFULLY";
    /** Sales days read before 'to' for the transactions behind the files. */
    static final int SALES_DAYS = 30;
    static final int TXNS_SHOWN = 50;
    /** The files C&S makes once each bank working day. */
    static final List<String> DAILY_KINDS = List.of("GEFU", "YESBANK_REPORT", "SMART_PAY_BDF", "SMART_PAY_BDF_SUMMARY");
    /** The daily set is generated around 09:31; until then a day is pending. */
    static final LocalTime DAILY_BY = LocalTime.of(10, 0);
    /** C&S stamps the payout release up to about a minute after the time in the payment file name (seen 30–40 s). */
    static final Duration RELEASE_LAG = Duration.ofMinutes(2);

    private static final String TS = "(\\d{4}-\\d{2}-\\d{2})_(\\d{2})-(\\d{2})-(\\d{2})";
    private static final Pattern PAYMENT = Pattern.compile("^PaymentFile-(\\d+)-([CD])-" + TS + "\\.[A-Za-z0-9]+$");
    private static final Pattern ADVICE = Pattern.compile("^payadv-(\\d+)-TXN1POST(CREDIT|DEBIT)-" + TS + "\\.[A-Za-z0-9]+$");
    private static final Pattern GEFU = Pattern.compile("^(\\d{6})_GEFU\\.txt$", Pattern.CASE_INSENSITIVE);
    private static final Pattern YESBANK = Pattern.compile("^PAYMENT_REPORT_YESBANK_TOUCANS_(\\d{8})\\.[A-Za-z0-9]+$");
    private static final Pattern BDF_SUMMARY = Pattern.compile("^SMART_PAY_BDF_SUMMARY_(\\d{10})\\d*\\.[A-Za-z0-9]+$");
    private static final Pattern BDF = Pattern.compile("^SMART_PAY_BDF(\\d{10})\\d*\\.[A-Za-z0-9]+$");
    private static final Pattern SWITCH_BDF = Pattern.compile("^TOUCAN_SWITCH_BDF_SUMMARY_(\\d{10})\\d*\\.[A-Za-z0-9]+$");
    private static final DateTimeFormatter YYMMDDHHMM = DateTimeFormatter.ofPattern("yyMMddHHmm");
    private static final DateTimeFormatter DDMMYY = DateTimeFormatter.ofPattern("ddMMyy");
    private static final DateTimeFormatter DDMMYYYY = DateTimeFormatter.ofPattern("ddMMyyyy");

    /** What the name says: kind, merchant / side for payment files, and the time (or only the date) in it. */
    record Named(String kind, String merchant, String direction, LocalDateTime at, LocalDate date) {
        String key() {
            return merchant + "|" + direction;
        }
    }

    /** One C&S transaction, as far as the payment files need it. */
    record Txn(String id, String rrn, String merchant, String merchantName, String direction, LocalDateTime sale, LocalDateTime released,
               String status, BigDecimal net) {}

    private record Cached(Instant at, List<FileRow> rows) {}

    private final CandsApiService api;
    private final BankCalendar calendar = BankCalendar.load();
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    public PaymentFilesService(CandsApiService api) {
        this.api = api;
    }

    public Map<String, Object> paymentFiles(LocalDate from, LocalDate to, boolean refresh) {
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
        Cached c = cache.get(key);
        Duration ttl = to.isBefore(today) ? Duration.ofMinutes(30) : Duration.ofMinutes(3);
        if (refresh || c == null || c.at().plus(ttl).isBefore(Instant.now())) {
            try {
                c = new Cached(Instant.now(), SchemeFilesService.fetch(api, s, from, to, "PAYMENT_FILES"));
                cache.put(key, c);
            } catch (Exception e) {
                String why = CandsApiService.describeError(e);
                log.warn("C&S payment files {} {}..{} failed: {}", s.code(), from, to, why);
                out.put("state", "ERROR");
                out.put("error", why);
                return out;
            }
        }
        // C&S transactions of the 30 sales days up to 'to' (loaded in the background on first use)
        LocalDate salesFrom = to.minusDays(SALES_DAYS);
        List<JsonNode> raw = api.rows(salesFrom, to);
        List<Txn> txns = raw == null ? null : raw.stream().map(PaymentFilesService::txn).filter(t -> t != null).toList();
        out.put("state", "READY");
        out.put("environment", s.code());
        out.put("fetchedAt", c.at());
        out.put("payoutsState", txns == null ? "LOADING" : "READY");
        out.put("payoutSalesFrom", salesFrom.toString());
        out.putAll(check(c.rows(), txns, from, to, LocalDateTime.now(CandsApiService.IST), calendar));
        return out;
    }

    static Txn txn(JsonNode n) {
        String merchant = CandsApiService.value(n, "merchantNumber");
        String direction = CandsApiService.value(n, "dbOrcrToMerchant");
        if (merchant.isEmpty() || direction.isEmpty()) return null;
        return new Txn(CandsApiService.value(n, "id"), CandsApiService.value(n, "rrn"), merchant, CandsApiService.value(n, "merchantName"), direction.toUpperCase(java.util.Locale.ROOT),
                time(CandsApiService.value(n, "salesDateTime")), time(CandsApiService.value(n, "paymentReleaseDate")),
                CandsApiService.value(n, "paymentReleaseStatusEnum"), num(CandsApiService.value(n, "netAmount")));
    }

    private static LocalDateTime time(String v) {
        if (v == null || v.length() < 19) return null;
        try {
            return LocalDateTime.parse(v.substring(0, 19));
        } catch (Exception e) {
            return null;
        }
    }

    static Named parse(String name) {
        if (name == null) return new Named("OTHER", null, null, null, null);
        Matcher m = PAYMENT.matcher(name);
        if (m.matches()) return timed("PAYMENT_FILE", m.group(1), "C".equals(m.group(2)) ? "CREDIT" : "DEBIT", m);
        m = ADVICE.matcher(name);
        if (m.matches()) return timed("PAYMENT_ADVICE", m.group(1), m.group(2), m);
        m = GEFU.matcher(name);
        if (m.matches()) return dated("GEFU", m.group(1), DDMMYY);
        m = YESBANK.matcher(name);
        if (m.matches()) return dated("YESBANK_REPORT", m.group(1), DDMMYYYY);
        m = BDF_SUMMARY.matcher(name);
        if (m.matches()) return minute("SMART_PAY_BDF_SUMMARY", m.group(1));
        m = BDF.matcher(name);
        if (m.matches()) return minute("SMART_PAY_BDF", m.group(1));
        m = SWITCH_BDF.matcher(name);
        if (m.matches()) return minute("SWITCH_BDF_SUMMARY", m.group(1));
        if (name.contains("Merchant_Payout_Report")) return new Named("MERCHANT_PAYOUT_REPORT", null, null, null, null);
        return new Named("OTHER", null, null, null, null);
    }

    private static Named timed(String kind, String merchant, String direction, Matcher m) {
        try {
            LocalDateTime at = LocalDateTime.parse(m.group(3) + "T" + m.group(4) + ":" + m.group(5) + ":" + m.group(6));
            return new Named(kind, merchant, direction, at, at.toLocalDate());
        } catch (Exception e) {
            return new Named(kind, merchant, direction, null, null);
        }
    }

    private static Named dated(String kind, String v, DateTimeFormatter f) {
        try {
            return new Named(kind, null, null, null, LocalDate.parse(v, f));
        } catch (Exception e) {
            return new Named(kind, null, null, null, null);
        }
    }

    private static Named minute(String kind, String v) {
        try {
            LocalDateTime at = LocalDateTime.parse(v, YYMMDDHHMM);
            return new Named(kind, null, null, at, at.toLocalDate());
        } catch (Exception e) {
            return new Named(kind, null, null, null, null);
        }
    }

    static boolean incoming(String kind) {
        return "MERCHANT_PAYOUT_REPORT".equals(kind);
    }

    static Map<String, Object> check(List<FileRow> rows, List<Txn> txns, LocalDate from, LocalDate to, LocalDateTime now) {
        return check(rows, txns, from, to, now, BankCalendar.load());
    }

    static Map<String, Object> check(List<FileRow> rows, List<Txn> txns, LocalDate from, LocalDate to, LocalDateTime now, BankCalendar calendar) {
        List<FileRow> files = rows.stream().filter(r -> r.day() != null && !r.day().isBefore(from) && !r.day().isAfter(to))
                .sorted(Comparator.comparing((FileRow r) -> String.valueOf(r.localTxnDate())).reversed()).toList();
        Map<FileRow, Named> named = new HashMap<>();
        files.forEach(r -> named.put(r, parse(r.fileName())));

        // the payment files of each merchant + side, by name time: a file carries what was released since the one before it that day
        Map<String, List<LocalDateTime>> fileTimes = new HashMap<>();
        Set<String> adviceKeys = new HashSet<>(), fileKeys = new HashSet<>();
        for (FileRow r : files) {
            Named n = named.get(r);
            if (n.at() == null) continue;
            if ("PAYMENT_FILE".equals(n.kind())) {
                fileTimes.computeIfAbsent(n.key(), k -> new ArrayList<>()).add(n.at());
                fileKeys.add(n.key() + "|" + n.at());
            } else if ("PAYMENT_ADVICE".equals(n.kind())) {
                adviceKeys.add(n.key() + "|" + n.at());
            }
        }
        fileTimes.values().forEach(l -> l.sort(null));
        // bank days: cands/bank-holidays.yml (Sundays, 2nd / 4th Saturdays, listed holidays)
        java.util.function.Predicate<LocalDate> bankDay = calendar::bankDay;
        Map<String, List<Txn>> txnsByKey = new HashMap<>();
        if (txns != null) for (Txn t : txns) txnsByKey.computeIfAbsent(t.merchant() + "|" + t.direction(), k -> new ArrayList<>()).add(t);
        Set<String> covered = new HashSet<>();

        List<Map<String, Object>> views = new ArrayList<>();
        long failed = 0, unmatched = 0, paymentFiles = 0, advices = 0, bankFiles = 0, other = 0, credit = 0, debit = 0;
        BigDecimal fileAmount = BigDecimal.ZERO, adviceAmount = BigDecimal.ZERO;
        Map<LocalDate, Map<String, List<FileRow>>> daily = new HashMap<>();
        for (FileRow r : files) {
            Named n = named.get(r);
            List<Map<String, Object>> checks = new ArrayList<>();
            boolean in = incoming(n.kind());
            boolean statusOk = in ? String.valueOf(r.fileStatus()).toUpperCase(java.util.Locale.ROOT).contains("PROCESSED SUCCESSFULLY")
                    : OK_STATUS.equals(r.fileStatus());
            checks.add(rule("STATUS", statusOk, "Status " + r.fileStatus() + (statusOk ? "" : ", expected " + (in ? "… PROCESSED SUCCESSFULLY" : OK_STATUS))));
            LocalDateTime gen = r.at();
            if (n.at() != null && gen != null) {
                // names to the minute (SMART_PAY_BDF…) are generated within that minute
                long secs = Duration.between(n.at(), gen).getSeconds();
                boolean ok = secs >= -60 && secs <= 300;
                checks.add(rule("NAME_TIME", ok, ok ? "Name time " + n.at().toLocalTime() + ", generated " + secs + " s later"
                        : "Name time " + n.at() + ", generated " + gen.withNano(0)));
            } else if (n.date() != null && r.day() != null) {
                boolean ok = n.date().equals(r.day());
                checks.add(rule("NAME_DATE", ok, ok ? "Date in name " + n.date() + " is the generation date"
                        : "Date in name " + n.date() + ", generated " + r.day()));
            } else {
                checks.add(info("NAME_TIME", false, "No name rule known for this file"));
            }
            Map<String, Object> v = new LinkedHashMap<>();
            List<Txn> carried = null;
            switch (n.kind()) {
                case "PAYMENT_FILE" -> {
                    paymentFiles++;
                    if ("CREDIT".equals(n.direction())) credit++; else debit++;
                    boolean advice = adviceKeys.contains(n.key() + "|" + n.at());
                    checks.add(info("ADVICE", advice, advice ? "Payment advice with the same merchant, side and time"
                            : "No payment advice with the same merchant, side and time"));
                    LocalDateTime twin = fileTimes.getOrDefault(n.key(), List.of()).stream()
                            .filter(t -> !t.equals(n.at()) && Math.abs(Duration.between(t, n.at()).getSeconds()) <= 60).findFirst().orElse(null);
                    if (twin != null) checks.add(info("REPEATED", false, "Another payment file of this merchant and side at " + twin.toLocalTime()));
                    if (txns != null) {
                        LocalDateTime since = previous(fileTimes.get(n.key()), n.at(), bankDay);
                        carried = txnsByKey.getOrDefault(n.key(), List.of()).stream()
                                .filter(t -> t.released() != null && t.released().isAfter(since.plus(RELEASE_LAG))
                                        && !t.released().isAfter(n.at().plus(RELEASE_LAG))).toList();
                        carried.forEach(t -> covered.add(t.id()));
                        LocalDateTime a = since.plus(RELEASE_LAG), b = n.at().plus(RELEASE_LAG);
                        String window = "released " + (a.toLocalDate().equals(b.toLocalDate()) ? a.toLocalTime().toString() : a.toString())
                                + " – " + b.toLocalTime() + " on " + b.toLocalDate() + " (file time + 2 min)";
                        BigDecimal sum = sum(carried);
                        fileAmount = fileAmount.add(sum);
                        checks.add(rule("TXNS", !carried.isEmpty(), carried.isEmpty()
                                ? "No C&S " + n.direction().toLowerCase() + " transaction of this merchant " + window + hint(txnsByKey.get(n.key()), n.at())
                                : carried.size() + " C&S transaction(s) " + window + ", net ₹" + sum.toPlainString()));
                    }
                }
                case "PAYMENT_ADVICE" -> {
                    advices++;
                    boolean file = fileKeys.contains(n.key() + "|" + n.at());
                    checks.add(info("PAYMENT_FILE", file, file ? "Payment file with the same merchant, side and time"
                            : "No payment file with the same merchant, side and time"));
                    if (txns != null) {
                        LocalDate day = n.at().toLocalDate(), yesterday = day.minusDays(1);
                        // on a bank day: the sales since the previous bank day (covers the weekend / holidays), else yesterday's
                        LocalDate first = bankDay.test(day) ? previousBankDay(day, bankDay) : yesterday;
                        carried = txnsByKey.getOrDefault(n.key(), List.of()).stream()
                                .filter(t -> t.sale() != null && !t.sale().toLocalDate().isBefore(first) && t.sale().toLocalDate().isBefore(day)).toList();
                        String days = first.equals(yesterday) ? "on " + yesterday + " (the day before)" : first + " – " + yesterday + " (since the previous bank day)";
                        BigDecimal sum = sum(carried);
                        adviceAmount = adviceAmount.add(sum);
                        checks.add(rule("TXNS", !carried.isEmpty(), carried.isEmpty()
                                ? "No C&S " + n.direction().toLowerCase() + " sale of this merchant " + days + hint(txnsByKey.get(n.key()), n.at())
                                : carried.size() + " C&S sale(s) " + days + ", net ₹" + sum.toPlainString()));
                    }
                }
                case "GEFU", "YESBANK_REPORT", "SMART_PAY_BDF", "SMART_PAY_BDF_SUMMARY", "SWITCH_BDF_SUMMARY", "MERCHANT_PAYOUT_REPORT" -> {
                    bankFiles++;
                    if (DAILY_KINDS.contains(n.kind()) && r.day() != null)
                        daily.computeIfAbsent(r.day(), d -> new HashMap<>()).computeIfAbsent(n.kind(), k -> new ArrayList<>()).add(r);
                    if ("SMART_PAY_BDF".equals(n.kind()) || "SMART_PAY_BDF_SUMMARY".equals(n.kind())) {
                        String partner = "SMART_PAY_BDF".equals(n.kind()) ? "SMART_PAY_BDF_SUMMARY" : "SMART_PAY_BDF";
                        boolean pair = n.at() != null && files.stream().map(named::get)
                                .anyMatch(x -> partner.equals(x.kind()) && n.at().equals(x.at()));
                        checks.add(info("PAIR", pair, pair ? "The " + label(partner) + " of the same time is there"
                                : "No " + label(partner) + " with the same time"));
                    }
                }
                default -> other++;
            }
            boolean hard = checks.stream().filter(x -> !Boolean.TRUE.equals(x.get("info"))).filter(x -> !"TXNS".equals(x.get("rule")))
                    .allMatch(x -> Boolean.TRUE.equals(x.get("ok")));
            boolean txnsOk = checks.stream().filter(x -> "TXNS".equals(x.get("rule"))).allMatch(x -> Boolean.TRUE.equals(x.get("ok")));
            String status = !hard ? "FAILED" : !txnsOk ? "UNMATCHED" : "OK";
            if (!hard) failed++;
            else if (!txnsOk) unmatched++;

            if (carried != null && !carried.isEmpty()) {
                v.put("txnCount", carried.size());
                v.put("txnAmount", sum(carried).toPlainString());
                v.put("txns", carried.stream().sorted(Comparator.comparing(Txn::sale, Comparator.nullsLast(Comparator.naturalOrder())))
                        .limit(TXNS_SHOWN).map(PaymentFilesService::txnView).toList());
            }
            v.put("id", r.id());
            v.put("generationDate", r.day() == null ? null : r.day().toString());
            v.put("generatedAt", r.localTxnDate());
            v.put("fileName", r.fileName());
            v.put("kind", n.kind());
            v.put("merchantNumber", n.merchant());
            v.put("merchantName", n.merchant() == null ? null : txnsByKey.getOrDefault(n.key(), List.of()).stream().map(Txn::merchantName).filter(x -> x != null && !x.isEmpty()).findFirst().orElse(null));
            v.put("direction", n.direction());
            v.put("fileStatus", r.fileStatus());
            v.put("fileFlag", r.fileFlag());
            v.put("fileTime", r.fileTime());
            v.put("status", status);
            v.put("checks", checks);
            views.add(v);
        }

        // payouts released (completed) in the range that no payment file carried, by merchant + side + release time
        Map<String, List<Txn>> uncovered = new LinkedHashMap<>();
        if (txns != null) {
            for (Txn t : txns) {
                if (t.released() == null || covered.contains(t.id())) continue;
                LocalDate d = t.released().toLocalDate();
                if (d.isBefore(from) || d.isAfter(to) || t.released().isAfter(now)) continue;
                if (!"COMPLETED".equalsIgnoreCase(t.status())) continue;
                uncovered.computeIfAbsent(t.merchant() + "|" + t.direction() + "|" + t.released(), k -> new ArrayList<>()).add(t);
            }
        }
        List<Map<String, Object>> withoutFile = new ArrayList<>();
        uncovered.forEach((k, ts) -> {
            Txn t = ts.get(0);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("merchantNumber", t.merchant());
            m.put("merchantName", t.merchantName());
            m.put("direction", t.direction());
            m.put("paymentDate", t.released().toString());
            m.put("paymentStatus", t.status());
            m.put("count", ts.size());
            m.put("netAmount", sum(ts).toPlainString());
            m.put("rrn", ts.size() == 1 ? t.rrn() : null);
            withoutFile.add(m);
        });
        withoutFile.sort(Comparator.comparing((Map<String, Object> m) -> String.valueOf(m.get("paymentDate"))).reversed());

        // the daily bank / BDF set
        List<Map<String, Object>> days = new ArrayList<>();
        long missing = 0;
        for (LocalDate d = to; !d.isBefore(from); d = d.minusDays(1)) {
            Map<String, Object> day = new LinkedHashMap<>();
            String closed = calendar.closed(d);
            boolean pending = d.equals(now.toLocalDate()) && now.toLocalTime().isBefore(DAILY_BY);
            day.put("date", d.toString());
            day.put("weekday", d.getDayOfWeek().toString());
            day.put("holiday", closed);
            Map<String, Object> cells = new LinkedHashMap<>();
            for (String k : DAILY_KINDS) {
                List<FileRow> got = daily.getOrDefault(d, Map.of()).getOrDefault(k, List.of());
                Map<String, Object> cell = new LinkedHashMap<>();
                String st = !got.isEmpty() ? (got.size() > 1 ? "GENERATED_" + got.size() : "GENERATED")
                        : closed != null ? "NOT_NEEDED" : d.isAfter(now.toLocalDate()) || pending ? "PENDING" : "MISSING";
                if ("MISSING".equals(st)) missing++;
                cell.put("status", st.startsWith("GENERATED") ? "GENERATED" : st);
                cell.put("count", got.size());
                cell.put("files", got.stream().map(FileRow::fileName).toList());
                cells.put(k, cell);
            }
            day.put("cells", cells);
            days.add(day);
        }

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("files", views.size());
        summary.put("paymentFiles", paymentFiles);
        summary.put("credit", credit);
        summary.put("debit", debit);
        summary.put("advices", advices);
        summary.put("bankFiles", bankFiles);
        summary.put("other", other);
        summary.put("failed", failed);
        summary.put("unmatched", unmatched);
        summary.put("dailyMissing", missing);
        summary.put("payoutsWithoutFile", withoutFile.size());
        summary.put("fileAmount", fileAmount.setScale(2, RoundingMode.HALF_UP).toPlainString());
        summary.put("adviceAmount", adviceAmount.setScale(2, RoundingMode.HALF_UP).toPlainString());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("summary", summary);
        out.put("dailyKinds", DAILY_KINDS);
        out.put("days", days);
        out.put("files", views);
        out.put("payoutsWithoutFile", withoutFile);
        return out;
    }

    /**
     * Start of the window of a payment file: the previous file of the merchant + side, but not before midnight – on a
     * bank day, not before the day after the previous bank day (the releases of a weekend / holiday go in that day's files).
     */
    private static LocalDateTime previous(List<LocalDateTime> times, LocalDateTime at, java.util.function.Predicate<LocalDate> bankDay) {
        LocalDate day = at.toLocalDate();
        LocalDateTime since = (bankDay.test(day) ? previousBankDay(day, bankDay).plusDays(1) : day).atStartOfDay();
        if (times != null) for (LocalDateTime t : times) if (t.isBefore(at) && t.isAfter(since)) since = t;
        return since;
    }

    static LocalDate previousBankDay(LocalDate day, java.util.function.Predicate<LocalDate> bankDay) {
        LocalDate d = day.minusDays(1);
        for (int i = 0; i < 10 && !bankDay.test(d); i++) d = d.minusDays(1);
        return d;
    }

    /** Where this merchant's transactions are, when none fits the file. */
    private static String hint(List<Txn> ts, LocalDateTime at) {
        if (ts == null || ts.isEmpty()) return "; no transaction of this merchant and side in the sales read";
        Txn near = ts.stream().filter(t -> t.released() != null)
                .min(Comparator.comparingLong(t -> Math.abs(Duration.between(t.released(), at).getSeconds()))).orElse(null);
        Txn last = ts.stream().filter(t -> t.sale() != null).max(Comparator.comparing(Txn::sale)).orElse(null);
        StringBuilder b = new StringBuilder();
        if (near != null) b.append("; nearest payout release ").append(near.released()).append(' ').append(near.status());
        if (last != null) b.append("; last sale ").append(last.sale());
        return b.toString();
    }

    private static Map<String, Object> txnView(Txn t) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", t.id());
        m.put("rrn", t.rrn());
        m.put("sale", t.sale() == null ? null : t.sale().toString());
        m.put("released", t.released() == null ? null : t.released().toString());
        m.put("status", t.status());
        m.put("net", t.net().toPlainString());
        return m;
    }

    private static String label(String kind) {
        return switch (kind) {
            case "SMART_PAY_BDF" -> "SMART_PAY_BDF file";
            case "SMART_PAY_BDF_SUMMARY" -> "SMART_PAY_BDF_SUMMARY file";
            default -> kind;
        };
    }

    private static BigDecimal sum(List<Txn> ts) {
        BigDecimal s = BigDecimal.ZERO;
        for (Txn t : ts) s = s.add(t.net());
        return s.setScale(2, RoundingMode.HALF_UP);
    }

    private static BigDecimal num(Object o) {
        try {
            return new BigDecimal(String.valueOf(o));
        } catch (Exception e) {
            return BigDecimal.ZERO;
        }
    }

    private static Map<String, Object> rule(String rule, boolean ok, String detail) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("rule", rule);
        m.put("ok", ok);
        m.put("detail", detail);
        return m;
    }

    /** Shown, but does not fail the file (the pairing is not confirmed as a rule yet). */
    private static Map<String, Object> info(String rule, boolean ok, String detail) {
        Map<String, Object> m = rule(rule, ok, detail);
        m.put("info", true);
        return m;
    }
}
