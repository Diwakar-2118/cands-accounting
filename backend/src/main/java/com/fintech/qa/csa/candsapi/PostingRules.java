package com.fintech.qa.csa.candsapi;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Accounting posting rules (category → TT code → debit / credit ledger) from {@code accounting/posting-rules.yml}.
 * Read-only reference data supplied by the user; used to label and check accounting entries, never to post them.
 */
@Component
public class PostingRules {

    public static class Platform {
        public String code;
        public String name;
        public String candsPlatform;
        public String source;
        public List<Rule> rules = new ArrayList<>();
    }

    public static class Rule {
        public String ttCode;
        public String category;
        public String debit = "";
        public String credit = "";
        public boolean incomplete;
        public String flag;
        /** Filled on load: platform code and the TT code of the compound entry this rule balances with. */
        public String platform;
        public String group;

        boolean hasDebit() { return debit != null && !debit.isBlank(); }
        boolean hasCredit() { return credit != null && !credit.isBlank(); }

        /** Ledger the given side should post to, or null when this category does not post that side. */
        public String ledgerFor(String side) {
            if ("DEBIT".equalsIgnoreCase(side)) return hasDebit() ? debit : null;
            if ("CREDIT".equalsIgnoreCase(side)) return hasCredit() ? credit : null;
            return null;
        }
    }

    public static class LedgerSpec {
        public String name;
        public String source;
        public List<String> debit = new ArrayList<>();
        public List<String> credit = new ArrayList<>();
    }

    static class File {
        public List<Platform> platforms = new ArrayList<>();
        public List<LedgerSpec> ledgers = new ArrayList<>();
    }

    /** ledger name -> "DEBIT|description key" / "CREDIT|description key" that post to it. */
    private final Map<String, java.util.Set<String>> ledgerLegs = new java.util.TreeMap<>();
    private final Map<String, String> ledgerSource = new HashMap<>();

    private final List<Platform> platforms;
    private final Map<String, Rule> byCategory = new HashMap<>();

    public PostingRules() {
        this(new ClassPathResource("accounting/posting-rules.yml"));
    }

    PostingRules(ClassPathResource resource) {
        ObjectMapper yaml = new ObjectMapper(new YAMLFactory()).configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, true);
        try (InputStream in = resource.getInputStream()) {
            File f = yaml.readValue(in, File.class);
            platforms = f.platforms;
            for (LedgerSpec l : f.ledgers) {
                l.debit.forEach(d -> leg(l.name, "DEBIT", d, l.source));
                l.credit.forEach(c -> leg(l.name, "CREDIT", c, l.source));
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read accounting/posting-rules.yml", e);
        }
        for (Platform p : platforms) {
            String group = null;
            for (Rule r : p.rules) {
                r.platform = p.code;
                if (r.incomplete) {
                    r.group = r.ttCode;
                } else if (r.hasDebit() && r.hasCredit()) {
                    group = r.ttCode;
                    r.group = group;
                } else {
                    // one-legged: balances with the nearest complete rule above it
                    r.group = group == null ? r.ttCode : group;
                }
                if (r.hasDebit()) leg(r.debit, "DEBIT", r.category, p.source);
                if (r.hasCredit()) leg(r.credit, "CREDIT", r.category, p.source);
                if (byCategory.put(key(r.category), r) != null) {
                    throw new IllegalStateException("Duplicate posting-rule category: " + r.category);
                }
            }
        }
    }

    private void leg(String ledger, String side, String description, String source) {
        ledgerLegs.computeIfAbsent(ledger.trim(), k -> new java.util.HashSet<>()).add(side + "|" + key(description));
        ledgerSource.putIfAbsent(ledger.trim(), source);
    }

    /** Every ledger name known from the rules, sorted. */
    public List<String> ledgers() {
        return new ArrayList<>(ledgerLegs.keySet());
    }

    public String ledgerSource(String ledger) {
        return ledgerSource.get(ledger);
    }

    /** True when an entry with this description and side posts to the ledger. */
    public boolean postsTo(String ledger, String description, String side) {
        java.util.Set<String> legs = ledgerLegs.get(ledger);
        return legs != null && description != null && side != null
                && legs.contains(side.toUpperCase(Locale.ROOT) + "|" + key(description));
    }

    public List<Platform> platforms() {
        return platforms;
    }

    /** The rule for an accounting entry description; dashes, spaces and case are normalised. */
    public Rule match(String description) {
        return description == null ? null : byCategory.get(key(description));
    }

    static String key(String s) {
        return s.replaceAll("[\\u2012\\u2013\\u2014\\u2015-]", "-").replaceAll("\\s+", " ").trim().toLowerCase(Locale.ROOT);
    }

    /** Check of one entry against its rule: OK, WRONG_SIDE (rule has no ledger on that side) or RULE_INCOMPLETE. */
    public static String check(Rule r, String side) {
        if (r == null) return null;
        if (r.ledgerFor(side) != null) return "OK";
        if (r.incomplete) return "RULE_INCOMPLETE";
        return "WRONG_SIDE";
    }

    /** Per-rule counts for one range, plus a balance check per compound group (debits = credits). */
    public static final class Tally {
        private final Map<String, BigDecimal[]> amounts = new HashMap<>();   // ttCode -> {debit, credit}
        private final Map<String, long[]> counts = new HashMap<>();          // ttCode -> {debitCount, creditCount, wrongSide}

        public void add(Rule r, String side, BigDecimal amount) {
            BigDecimal[] a = amounts.computeIfAbsent(r.ttCode, k -> new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO});
            long[] c = counts.computeIfAbsent(r.ttCode, k -> new long[3]);
            boolean debit = "DEBIT".equalsIgnoreCase(side);
            if (debit) { a[0] = a[0].add(amount); c[0]++; } else { a[1] = a[1].add(amount); c[1]++; }
            if ("WRONG_SIDE".equals(check(r, side))) c[2]++;
        }

        public List<Map<String, Object>> view(List<Platform> platforms) {
            List<Map<String, Object>> out = new ArrayList<>();
            for (Platform p : platforms) {
                Map<String, BigDecimal[]> groups = new HashMap<>();
                for (Rule r : p.rules) {
                    BigDecimal[] a = amounts.get(r.ttCode);
                    if (a == null) continue;
                    BigDecimal[] g = groups.computeIfAbsent(r.group, k -> new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO});
                    g[0] = g[0].add(a[0]);
                    g[1] = g[1].add(a[1]);
                }
                List<Map<String, Object>> rules = new ArrayList<>();
                for (Rule r : p.rules) {
                    BigDecimal[] a = amounts.getOrDefault(r.ttCode, new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO});
                    long[] c = counts.getOrDefault(r.ttCode, new long[3]);
                    BigDecimal[] g = groups.get(r.group);
                    String status;
                    if (c[0] + c[1] == 0) status = "NOT_POSTED";
                    else if (c[2] > 0) status = "WRONG_SIDE";
                    else if (r.incomplete) status = "RULE_INCOMPLETE";
                    else status = g != null && g[0].compareTo(g[1]) == 0 ? "BALANCED" : "UNBALANCED";
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("ttCode", r.ttCode);
                    m.put("category", r.category);
                    m.put("debitLedger", r.debit);
                    m.put("creditLedger", r.credit);
                    m.put("group", r.group);
                    m.put("flag", r.flag);
                    m.put("debitCount", c[0]);
                    m.put("debit", a[0].toPlainString());
                    m.put("creditCount", c[1]);
                    m.put("credit", a[1].toPlainString());
                    m.put("wrongSide", c[2]);
                    if (g != null) m.put("groupDifference", g[0].subtract(g[1]).toPlainString());
                    m.put("status", status);
                    rules.add(m);
                }
                Map<String, Object> pv = new LinkedHashMap<>();
                pv.put("code", p.code);
                pv.put("name", p.name);
                pv.put("candsPlatform", p.candsPlatform);
                pv.put("source", p.source);
                pv.put("rules", rules);
                out.add(pv);
            }
            return out;
        }
    }
}
