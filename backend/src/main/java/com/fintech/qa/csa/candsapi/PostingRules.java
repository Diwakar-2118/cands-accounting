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
        /** Module → text the entries of that module carry after the category, e.g. "Outgoing Claims" → " - Outgoing". */
        public Map<String, String> moduleSuffix = new HashMap<>();
        public List<Rule> rules = new ArrayList<>();
    }

    public static class Rule {
        public String ttCode;
        public String module;
        public String category;
        /** Descriptions as actually posted, where they differ from the category in the table. */
        public List<String> posted = new ArrayList<>();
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
    /** description key → rules posted with it (the same category can be in several tables, e.g. "Credit Adjustment"). */
    private final Map<String, List<Rule>> byCategory = new HashMap<>();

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
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (Platform p : platforms) {
            String group = null;
            for (Rule r : p.rules) {
                r.platform = p.code;
                if (!ids.add(p.code + ":" + r.ttCode)) throw new IllegalStateException("Duplicate TT code " + r.ttCode + " in " + p.code);
                if (r.group != null && !r.group.isBlank()) {
                    if (r.hasDebit() && r.hasCredit()) group = r.ttCode;   // explicit group (from the table file)
                } else if (r.incomplete) {
                    r.group = r.ttCode;
                } else if (r.hasDebit() && r.hasCredit()) {
                    group = r.ttCode;
                    r.group = group;
                } else {
                    // one-legged: balances with the nearest complete rule above it
                    r.group = group == null ? r.ttCode : group;
                }
                for (String d : descriptions(p, r)) {
                    if (r.hasDebit()) for (String l : ledgerNames(r.debit)) leg(l, "DEBIT", d, p.source);
                    if (r.hasCredit()) for (String l : ledgerNames(r.credit)) leg(l, "CREDIT", d, p.source);
                    List<Rule> list = byCategory.computeIfAbsent(key(d), k -> new ArrayList<>());
                    if (!list.contains(r)) list.add(r);
                }
            }
        }
    }

    /** Category, the posted spellings and, for modules with a suffix, "category without (SMS & DMS)" + suffix. */
    private static List<String> descriptions(Platform p, Rule r) {
        List<String> out = new ArrayList<>();
        out.add(r.category);
        out.addAll(r.posted);
        String suffix = r.module == null ? null : p.moduleSuffix.get(r.module);
        if (suffix != null) out.add(r.category.replaceAll("\\((SMS & DMS|DMS)\\)", "").trim() + suffix);
        return out;
    }

    /** A ledger cell can hold "A / B" (two ledgers); "Cash/Card/UPI/Merchant Account" (no spaces) is one name. */
    static List<String> ledgerNames(String cell) {
        List<String> out = new ArrayList<>();
        for (String s : cell.split(" / ")) if (!s.isBlank()) out.add(s.trim());
        return out;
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
        return match(description, null);
    }

    /** As {@link #match(String)}; when several tables use the description, the rule that posts this side wins. */
    public Rule match(String description, String side) {
        List<Rule> list = description == null ? null : byCategory.get(key(description));
        if (list == null || list.isEmpty()) return null;
        if (side != null) for (Rule r : list) if (r.ledgerFor(side) != null) return r;
        return list.get(0);
    }

    /** Every rule an entry description matches (more than one when tables share a category name). */
    public List<Rule> matches(String description) {
        return description == null ? List.of() : byCategory.getOrDefault(key(description), List.of());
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
    /** True when the group has a rule posting both legs, so its debits and credits must balance. */
    static boolean balanced(Platform p, String group) {
        for (Rule r : p.rules) if (group.equals(r.group) && r.hasDebit() && r.hasCredit()) return true;
        return false;
    }

    public static final class Tally {
        private final Map<String, BigDecimal[]> amounts = new HashMap<>();   // ttCode -> {debit, credit}
        private final Map<String, long[]> counts = new HashMap<>();          // ttCode -> {debitCount, creditCount, wrongSide}

        public void add(Rule r, String side, BigDecimal amount) {
            BigDecimal[] a = amounts.computeIfAbsent(id(r), k -> new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO});
            long[] c = counts.computeIfAbsent(id(r), k -> new long[3]);
            boolean debit = "DEBIT".equalsIgnoreCase(side);
            if (debit) { a[0] = a[0].add(amount); c[0]++; } else { a[1] = a[1].add(amount); c[1]++; }
            if ("WRONG_SIDE".equals(check(r, side))) c[2]++;
        }

        private static String id(Rule r) { return r.platform + ":" + r.ttCode; }

        public List<Map<String, Object>> view(List<Platform> platforms) {
            List<Map<String, Object>> out = new ArrayList<>();
            for (Platform p : platforms) {
                Map<String, BigDecimal[]> groups = new HashMap<>();
                for (Rule r : p.rules) {
                    BigDecimal[] a = amounts.get(id(r));
                    if (a == null) continue;
                    BigDecimal[] g = groups.computeIfAbsent(r.group, k -> new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO});
                    g[0] = g[0].add(a[0]);
                    g[1] = g[1].add(a[1]);
                }
                List<Map<String, Object>> rules = new ArrayList<>();
                for (Rule r : p.rules) {
                    BigDecimal[] a = amounts.getOrDefault(id(r), new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO});
                    long[] c = counts.getOrDefault(id(r), new long[3]);
                    BigDecimal[] g = groups.get(r.group);
                    String status;
                    if (c[0] + c[1] == 0) status = "NOT_POSTED";
                    else if (c[2] > 0) status = "WRONG_SIDE";
                    else if (r.incomplete) status = "RULE_INCOMPLETE";
                    else if (!balanced(p, r.group)) status = "POSTED";   // one-legged entry with no two-legged partner
                    else status = g != null && g[0].compareTo(g[1]) == 0 ? "BALANCED" : "UNBALANCED";
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", id(r));
                    m.put("ttCode", r.ttCode);
                    m.put("module", r.module);
                    m.put("posted", r.posted);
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
