package com.fintech.qa.csa.candsapi;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Accounting validation, ledger style: the accounting entries posted in a date range (read-only), with debit / credit
 * columns, a running balance over the rows shown, totals per description, and a cross-check of every entry's RRN
 * against the C&S transactions of the same dates. Nothing is written anywhere.
 */
@Service
public class AccountingLedgerService {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final long TTL_SECONDS = 180;
    private static final int PER_COLLECTION_LIMIT = 20_000;

    private final AccountingLookup lookup;
    private final CandsApiService cands;
    private final PostingRules postingRules;
    private final ExecutorService pool = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "accounting-ledger");
        t.setDaemon(true);
        return t;
    });
    private final Map<String, Job> jobs = new ConcurrentHashMap<>();

    public AccountingLedgerService(AccountingLookup lookup, CandsApiService cands, PostingRules postingRules) {
        this.postingRules = postingRules;
        this.lookup = lookup;
        this.cands = cands;
    }

    @PreDestroy
    void stop() {
        pool.shutdownNow();
    }

    private static final class Job {
        volatile String state = "LOADING";
        volatile String error;
        volatile Instant finishedAt;
        volatile List<AccountingLookup.Entry> entries = List.of();
        volatile int collectionsScanned;
        volatile long ms;
    }

    public Map<String, Object> ledger(LocalDate from, LocalDate to, String q, String description, String side, String line,
                                      String collection, String cands, boolean refresh, int page, int size) {
        return ledger(from, to, q, description, side, line, collection, cands, null, refresh, page, size);
    }

    /** @param tt a TT code (e.g. PU001), a posting-rule platform code (PC, PU), or a check (WRONG_SIDE, NO_RULE). */
    public Map<String, Object> ledger(LocalDate from, LocalDate to, String q, String description, String side, String line,
                                      String collection, String cands, String tt, boolean refresh, int page, int size) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (!lookup.available()) {
            out.put("state", "UNAVAILABLE");
            out.put("message", "The source database of this environment is not connected");
            return out;
        }
        if (to.isBefore(from)) throw new IllegalArgumentException("'to' is before 'from'");
        if (from.plusDays(31).isBefore(to)) throw new IllegalArgumentException("At most 31 days per request");
        Job job = job(from, to, refresh);
        out.put("state", job.state);
        out.put("error", job.error);
        out.put("database", lookup.database());
        out.put("finishedAt", job.finishedAt);
        out.put("collectionsScanned", job.collectionsScanned);
        out.put("ms", job.ms);

        Map<String, Object> csSummary = this.cands.summary(from, to, false);
        Object csState = csSummary.get("state");
        Map<String, JsonNode> csByRrn = this.cands.byRrn(from, to);
        boolean csDown = csByRrn == null && ("ERROR".equals(csState) || "NOT_CONFIGURED".equals(csState));
        out.put("candsState", csByRrn != null ? "READY" : csDown ? "UNAVAILABLE" : "LOADING");
        if (csDown) out.put("candsMessage", "C&S check unavailable: " + (csSummary.get("error") != null ? csSummary.get("error") : csSummary.get("message")));

        String needle = q == null ? "" : q.trim().toLowerCase(Locale.ROOT);
        List<Map<String, Object>> rows = new ArrayList<>();
        Map<String, Totals> byDescription = new TreeMap<>();
        Totals totals = new Totals();
        TreeSet<String> descriptions = new TreeSet<>();
        TreeSet<String> collections = new TreeSet<>();
        TreeSet<String> lines = new TreeSet<>();
        long notInCands = 0;
        PostingRules.Tally tally = new PostingRules.Tally();
        Map<String, Totals> noRule = new TreeMap<>();
        TreeSet<String> searchedPlatforms = new TreeSet<>();   // C&S platform (processor) of the searched transaction   // posted descriptions that no TT-code table covers
        BigDecimal balance = BigDecimal.ZERO;
        for (AccountingLookup.Entry e : job.entries) {
            if (e.description() != null) descriptions.add(e.description());
            collections.add(e.collection());
            if (e.line() != null) lines.add(e.line());
            JsonNode cs = csByRrn == null || e.rrn() == null ? null : csByRrn.get(e.rrn());
            String candsMark = csByRrn == null ? (csDown ? "UNKNOWN" : "CHECKING") : cs != null ? "IN" : "NOT_IN";
            if ("NOT_IN".equals(candsMark)) notInCands++;
            PostingRules.Rule rule = postingRules.match(e.description(), e.side());
            String ruleCheck = PostingRules.check(rule, e.side());
            // With a search (RRN / txn id), the TT-code tally covers only that transaction's entries.
            boolean hit = needle.isEmpty() || contains(e.rrn(), needle) || contains(e.description(), needle)
                    || cs != null && contains(CandsApiService.text(cs, "id"), needle);
            if (hit && cs != null && !needle.isEmpty()) searchedPlatforms.add(CandsApiService.text(cs, "platformType"));
            if (hit && rule != null) tally.add(rule, e.side(), amount(e.amount()));
            else if (hit) noRule.computeIfAbsent(String.valueOf(e.description()), k -> new Totals())
                    .add("DEBIT".equalsIgnoreCase(e.side()), "CREDIT".equalsIgnoreCase(e.side()), amount(e.amount()));
            if (!blank(tt) && !(rule != null && (tt.equalsIgnoreCase(rule.platform + ":" + rule.ttCode) || tt.equalsIgnoreCase(rule.ttCode) || tt.equalsIgnoreCase(rule.platform))
                    || tt.equalsIgnoreCase(ruleCheck) || "NO_RULE".equalsIgnoreCase(tt) && rule == null)) continue;
            if (!blank(description) && !description.equals(e.description())) continue;
            if (!blank(side) && !side.equalsIgnoreCase(e.side())) continue;
            if (!blank(line) && !line.equals(e.line())) continue;
            if (!blank(collection) && !collection.equals(e.collection())) continue;
            if (!blank(cands) && !cands.equalsIgnoreCase(candsMark)) continue;
            if (!needle.isEmpty() && !(contains(e.rrn(), needle) || contains(e.description(), needle)
                    || cs != null && contains(CandsApiService.text(cs, "id"), needle))) continue;
            BigDecimal amount = amount(e.amount());
            boolean debit = "DEBIT".equalsIgnoreCase(e.side());
            boolean credit = "CREDIT".equalsIgnoreCase(e.side());
            if (debit) balance = balance.add(amount);
            if (credit) balance = balance.subtract(amount);
            totals.add(debit, credit, amount);
            byDescription.computeIfAbsent(String.valueOf(e.description()), k -> new Totals()).add(debit, credit, amount);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("postedAt", e.postedAt() == null ? null : e.postedAt().toInstant().toString());
            m.put("description", e.description());
            m.put("side", e.side());
            m.put("debit", debit ? amount.toPlainString() : null);
            m.put("credit", credit ? amount.toPlainString() : null);
            m.put("balance", balance.toPlainString());
            m.put("currency", e.currency());
            m.put("rrn", e.rrn());
            m.put("line", e.line());
            m.put("collection", e.collection());
            m.put("cands", candsMark);
            if (rule != null) {
                m.put("ttCode", rule.ttCode);
                m.put("ruleId", rule.platform + ":" + rule.ttCode);
                m.put("ruleSet", rule.platform);
                m.put("expectedLedger", rule.ledgerFor(e.side()));
                m.put("ruleCheck", ruleCheck);
            }
            if (cs != null) {
                Map<String, Object> c = new LinkedHashMap<>();
                for (String f : List.of("id", "platformType", "schemeCode", "txnStatus", "salesDateTime", "merchantName")) c.put(f, CandsApiService.text(cs, f));
                c.put("amount", cs.path("txnAmount").path("value").asText(""));
                m.put("candsTxn", c);
            }
            rows.add(m);
        }
        int pages = Math.max(1, (rows.size() + size - 1) / size);
        int p = Math.min(Math.max(page, 0), pages - 1);
        out.put("total", rows.size());
        out.put("page", p);
        out.put("size", size);
        out.put("rows", rows.subList(Math.min(rows.size(), p * size), Math.min(rows.size(), (p + 1) * size)));
        out.put("totals", totals.view());
        out.put("closingBalance", balance.toPlainString());
        List<Map<String, Object>> desc = new ArrayList<>();
        byDescription.forEach((k, t) -> {
            Map<String, Object> v = t.view();
            v.put("description", k);
            desc.add(v);
        });
        out.put("byDescription", desc);
        out.put("entriesInRange", job.entries.size());
        out.put("notInCands", csByRrn == null ? null : notInCands);
        out.put("descriptions", descriptions);
        out.put("collections", collections);
        out.put("lines", lines);
        out.put("postingRules", tally.view(postingRules.platforms()));
        List<Map<String, Object>> unmatched = new ArrayList<>();
        noRule.forEach((k, t) -> {
            Map<String, Object> v = t.view();
            v.put("description", k);
            unmatched.add(v);
        });
        out.put("withoutRule", unmatched);
        out.put("rulesFor", needle.isEmpty() ? null : q.trim());
        out.put("rulesForPlatforms", searchedPlatforms);
        return out;
    }

    private Job job(LocalDate from, LocalDate to, boolean refresh) {
        String key = from + "|" + to;
        Job job = jobs.get(key);
        boolean stale = job != null && job.finishedAt != null && job.finishedAt.plusSeconds(TTL_SECONDS).isBefore(Instant.now());
        if (job == null || stale || refresh && !"LOADING".equals(job.state)) {
            Job fresh = new Job();
            if (job != null) {
                fresh.entries = job.entries;
                fresh.collectionsScanned = job.collectionsScanned;
            }
            jobs.put(key, fresh);
            boolean archives = from.isBefore(LocalDate.now(IST).minusDays(30));
            pool.submit(() -> {
                try {
                    Date f = Date.from(from.atStartOfDay(IST).toInstant());
                    Date t = Date.from(to.plusDays(1).atStartOfDay(IST).toInstant());
                    AccountingLookup.Result r = lookup.postedBetween(f, t, archives, PER_COLLECTION_LIMIT);
                    List<AccountingLookup.Entry> all = new ArrayList<>();
                    r.byRrn().values().forEach(all::addAll);
                    all.sort(Comparator.comparing((AccountingLookup.Entry e) -> e.postedAt() == null ? new Date(0) : e.postedAt())
                            .thenComparing(e -> String.valueOf(e.rrn())));
                    fresh.entries = all;
                    fresh.collectionsScanned = r.collectionsScanned();
                    fresh.ms = r.ms();
                    fresh.error = null;
                    fresh.state = "READY";
                } catch (Exception e) {
                    fresh.error = "Accounting lookup failed: " + e.getClass().getSimpleName();
                    fresh.state = "ERROR";
                } finally {
                    fresh.finishedAt = Instant.now();
                }
            });
            job = fresh;
        }
        return job;
    }

    /**
     * Accounting Entry view of one ledger: per posting day and description, debit / credit count and amount and the
     * running balance (DR positive). Which entries post to the ledger comes from the posting rules (description + side).
     * Opening balances are not read, so the balance is the movement from the start of the range.
     */
    public Map<String, Object> ledgerEntries(LocalDate from, LocalDate to, String ledgerName, boolean refresh, int page, int size) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ledgers", postingRules.ledgers());
        if (!lookup.available()) {
            out.put("state", "UNAVAILABLE");
            out.put("message", "The source database of this environment is not connected");
            return out;
        }
        if (to.isBefore(from)) throw new IllegalArgumentException("'to' is before 'from'");
        if (from.plusDays(31).isBefore(to)) throw new IllegalArgumentException("At most 31 days per request");
        if (ledgerName == null || ledgerName.isBlank()) {
            out.put("state", "NO_LEDGER");
            return out;
        }
        if (!postingRules.ledgers().contains(ledgerName)) throw new IllegalArgumentException("Unknown ledger: " + ledgerName);
        Job job = job(from, to, refresh);
        out.put("state", job.state);
        out.put("error", job.error);
        out.put("finishedAt", job.finishedAt);
        out.put("ms", job.ms);
        out.put("ledger", ledgerName);
        out.put("source", postingRules.ledgerSource(ledgerName));
        // day|description -> totals, in posting order
        Map<String, Totals> byDay = new LinkedHashMap<>();
        Map<String, String[]> keys = new LinkedHashMap<>();
        for (AccountingLookup.Entry e : job.entries) {
            if (!postingRules.postsTo(ledgerName, e.description(), e.side())) continue;
            String day = e.postedAt() == null ? "" : e.postedAt().toInstant().atZone(IST).toLocalDate().toString();
            String k = day + "|" + e.description();
            keys.putIfAbsent(k, new String[]{day, e.description()});
            boolean debit = "DEBIT".equalsIgnoreCase(e.side());
            byDay.computeIfAbsent(k, x -> new Totals()).add(debit, !debit, amount(e.amount()));
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        BigDecimal balance = BigDecimal.ZERO;
        Totals all = new Totals();
        List<String> ordered = new ArrayList<>(keys.keySet());
        ordered.sort(Comparator.comparing((String k) -> keys.get(k)[0]));   // stable: keeps posting order within a day
        for (String k : ordered) {
            Totals t = byDay.get(k);
            balance = balance.add(t.debit).subtract(t.credit);
            all.debitCount += t.debitCount; all.creditCount += t.creditCount;
            all.debit = all.debit.add(t.debit); all.credit = all.credit.add(t.credit);
            Map<String, Object> m = t.view();
            m.put("date", keys.get(k)[0]);
            m.put("description", keys.get(k)[1]);
            m.put("balance", balance.toPlainString());
            rows.add(m);
        }
        int pages = Math.max(1, (rows.size() + size - 1) / size);
        int p = Math.min(Math.max(page, 0), pages - 1);
        out.put("total", rows.size());
        out.put("page", p);
        out.put("size", size);
        out.put("rows", rows.subList(Math.min(rows.size(), p * size), Math.min(rows.size(), (p + 1) * size)));
        out.put("totals", all.view());
        out.put("closingMovement", balance.toPlainString());
        return out;
    }

    /** The single postings behind one Accounting Entry row (one ledger, day and description), for drill-down to C&S. */
    public Map<String, Object> ledgerEntryItems(LocalDate from, LocalDate to, String ledgerName, String day, String description) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (!lookup.available()) {
            out.put("state", "UNAVAILABLE");
            return out;
        }
        if (to.isBefore(from)) throw new IllegalArgumentException("'to' is before 'from'");
        if (from.plusDays(31).isBefore(to)) throw new IllegalArgumentException("At most 31 days per request");
        if (!postingRules.ledgers().contains(ledgerName)) throw new IllegalArgumentException("Unknown ledger: " + ledgerName);
        Job job = job(from, to, false);
        out.put("state", job.state);
        List<Map<String, Object>> items = new ArrayList<>();
        for (AccountingLookup.Entry e : job.entries) {
            if (!postingRules.postsTo(ledgerName, e.description(), e.side())) continue;
            if (!java.util.Objects.equals(e.description(), description)) continue;
            String d = e.postedAt() == null ? "" : e.postedAt().toInstant().atZone(IST).toLocalDate().toString();
            if (!d.equals(day == null ? "" : day)) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("rrn", e.rrn());
            m.put("side", e.side());
            m.put("line", e.line());
            m.put("amount", amount(e.amount()).toPlainString());
            m.put("currency", e.currency());
            m.put("postedAt", e.postedAt() == null ? null : e.postedAt().toInstant().toString());
            items.add(m);
        }
        items.sort(Comparator.comparing((Map<String, Object> m) -> String.valueOf(m.get("postedAt"))));
        out.put("items", items);
        return out;
    }

    private static final class Totals {
        long debitCount;
        long creditCount;
        BigDecimal debit = BigDecimal.ZERO;
        BigDecimal credit = BigDecimal.ZERO;

        void add(boolean isDebit, boolean isCredit, BigDecimal amount) {
            if (isDebit) {
                debitCount++;
                debit = debit.add(amount);
            }
            if (isCredit) {
                creditCount++;
                credit = credit.add(amount);
            }
        }

        Map<String, Object> view() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("debitCount", debitCount);
            m.put("debit", debit.toPlainString());
            m.put("creditCount", creditCount);
            m.put("credit", credit.toPlainString());
            m.put("net", debit.subtract(credit).toPlainString());
            return m;
        }
    }

    private static BigDecimal amount(String s) {
        try {
            return s == null ? BigDecimal.ZERO : new BigDecimal(s);
        } catch (NumberFormatException e) {
            return BigDecimal.ZERO;
        }
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static boolean contains(String s, String needle) {
        return s != null && s.toLowerCase(Locale.ROOT).contains(needle);
    }
}
