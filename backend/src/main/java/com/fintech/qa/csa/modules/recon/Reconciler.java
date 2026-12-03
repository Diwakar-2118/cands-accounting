package com.fintech.qa.csa.modules.recon;

import com.fintech.qa.csa.config.PlatformConfig.LifecycleRules;
import com.fintech.qa.csa.core.MoneyReader;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Generic keyed reconciliation of two record sets. Pure (no I/O).
 * With {@link LifecycleRules} it also classifies reversals, refunds, partial clearing, late presentment and pending
 * items so that legitimate lifecycle events are not reported as defects.
 */
public class Reconciler {

    public enum Code {
        MATCHED(false), PARTIAL(false), REVERSED(false), REFUND(false), PENDING(false),
        LATE(true), MISSING_IN_RIGHT(true), MISSING_IN_LEFT(true), DUPLICATE_LEFT(true), DUPLICATE_RIGHT(true),
        AMOUNT_MISMATCH(true), CURRENCY_MISMATCH(true), INVALID_AMOUNT(true);

        public final boolean defect;

        Code(boolean defect) {
            this.defect = defect;
        }
    }

    /** One side's record, already normalised. amount null = missing / unparseable. */
    public record Item(String key, BigDecimal amount, String currency, String type, LocalDate date, String drCr,
                       String collection, String documentId, String transactionRef, String processor,
                       String paymentMethod) {
    }

    public record Match(Code code, String key, Item left, Item right, String expected, String actual, String reason) {
    }

    public static class Result {
        public long leftCount;
        public long rightCount;
        public Map<String, BigDecimal> leftTotalByCcy = new LinkedHashMap<>();
        public Map<String, BigDecimal> rightTotalByCcy = new LinkedHashMap<>();
        public BigDecimal leftDebit = BigDecimal.ZERO;
        public BigDecimal leftCredit = BigDecimal.ZERO;
        public BigDecimal rightDebit = BigDecimal.ZERO;
        public BigDecimal rightCredit = BigDecimal.ZERO;
        public Map<Code, Long> counts = new EnumMap<>(Code.class);
        public List<Match> matches = new ArrayList<>();

        public long count(Code c) {
            return counts.getOrDefault(c, 0L);
        }

        void add(Match m) {
            matches.add(m);
            counts.merge(m.code(), 1L, Long::sum);
        }
    }

    private final BigDecimal tolerance;
    private final LifecycleRules lifecycle;
    private final List<String> debitValuesLeft;
    private final List<String> creditValuesLeft;
    private final List<String> debitValuesRight;
    private final List<String> creditValuesRight;

    public Reconciler(BigDecimal tolerance, LifecycleRules lifecycle,
                      List<String> debitValuesLeft, List<String> creditValuesLeft,
                      List<String> debitValuesRight, List<String> creditValuesRight) {
        this.tolerance = tolerance == null ? BigDecimal.ZERO : tolerance.abs();
        this.lifecycle = lifecycle;
        this.debitValuesLeft = debitValuesLeft == null ? List.of() : debitValuesLeft;
        this.creditValuesLeft = creditValuesLeft == null ? List.of() : creditValuesLeft;
        this.debitValuesRight = debitValuesRight == null ? List.of() : debitValuesRight;
        this.creditValuesRight = creditValuesRight == null ? List.of() : creditValuesRight;
    }

    public Reconciler(BigDecimal tolerance, LifecycleRules lifecycle) {
        this(tolerance, lifecycle, null, null, null, null);
    }

    /**
     * @param asOf business date used for "pending" ageing
     */
    public Result reconcile(List<Item> left, List<Item> right, LocalDate asOf) {
        Result res = new Result();
        res.leftCount = left.size();
        res.rightCount = right.size();
        Map<String, List<Item>> l = group(left, res.leftTotalByCcy, true, res);
        Map<String, List<Item>> r = group(right, res.rightTotalByCcy, false, res);

        for (Map.Entry<String, List<Item>> e : l.entrySet()) {
            String key = e.getKey();
            List<Item> ls = e.getValue();
            List<Item> rs = r.getOrDefault(key, List.of());
            Item primary = ls.get(0);
            for (int i = 1; i < ls.size(); i++) {
                res.add(new Match(Code.DUPLICATE_LEFT, key, ls.get(i), null, "1 record", ls.size() + " records",
                        "Key appears " + ls.size() + " times on the left side"));
            }
            if (rs.isEmpty()) {
                res.add(unmatchedLeft(key, primary, asOf));
                continue;
            }
            if (rs.size() > 1) {
                if (lifecycle != null && lifecycle.partialAllowed && sumWithinLeft(primary, rs)) {
                    for (Item ri : rs) {
                        res.add(new Match(Code.PARTIAL, key, primary, ri, fmt(primary.amount()), fmt(ri.amount()),
                                "Partial clearing " + (rs.indexOf(ri) + 1) + " of " + rs.size()));
                    }
                    continue;
                }
                for (int i = 1; i < rs.size(); i++) {
                    res.add(new Match(Code.DUPLICATE_RIGHT, key, primary, rs.get(i), "1 record", rs.size() + " records",
                            "Key appears " + rs.size() + " times on the right side"));
                }
            }
            res.add(compare(key, primary, rs.get(0)));
        }
        for (Map.Entry<String, List<Item>> e : r.entrySet()) {
            if (l.containsKey(e.getKey())) continue;
            List<Item> rs = e.getValue();
            for (int i = 1; i < rs.size(); i++) {
                res.add(new Match(Code.DUPLICATE_RIGHT, e.getKey(), null, rs.get(i), "1 record", rs.size() + " records",
                        "Key appears " + rs.size() + " times on the right side"));
            }
            Item ri = rs.get(0);
            if (lifecycle != null && ri.type() != null && lifecycle.refundTypeValues.contains(ri.type())) {
                res.add(new Match(Code.REFUND, e.getKey(), null, ri, null, ri.type(), "Refund without original on the left side"));
            } else {
                res.add(new Match(Code.MISSING_IN_LEFT, e.getKey(), null, ri, "present on left", "missing",
                        "Record exists on the right side only"));
            }
        }
        return res;
    }

    private Match unmatchedLeft(String key, Item li, LocalDate asOf) {
        if (lifecycle != null) {
            if (li.type() != null && lifecycle.reversalTypeValues.contains(li.type())) {
                return new Match(Code.REVERSED, key, li, null, null, li.type(), "Reversed / voided – no counterpart expected");
            }
            if (lifecycle.pendingWithinDays != null && li.date() != null && asOf != null
                    && ChronoUnit.DAYS.between(li.date(), asOf) < lifecycle.pendingWithinDays) {
                return new Match(Code.PENDING, key, li, null, "within " + lifecycle.pendingWithinDays + " days", "not yet present",
                        "Counterpart not yet expected");
            }
        }
        return new Match(Code.MISSING_IN_RIGHT, key, li, null, "present on right", "missing", "Record exists on the left side only");
    }

    private Match compare(String key, Item li, Item ri) {
        if (li.amount() == null || ri.amount() == null) {
            return new Match(Code.INVALID_AMOUNT, key, li, ri, "valid amounts", fmt(li.amount()) + " / " + fmt(ri.amount()),
                    "Amount missing or not a valid decimal on one side");
        }
        if (!Objects.equals(li.currency(), ri.currency())) {
            return new Match(Code.CURRENCY_MISMATCH, key, li, ri, li.currency(), ri.currency(), "Currency differs");
        }
        BigDecimal diff = li.amount().subtract(ri.amount()).abs();
        if (diff.compareTo(tolerance) > 0) {
            if (lifecycle != null && lifecycle.partialAllowed && ri.amount().signum() > 0
                    && ri.amount().compareTo(li.amount()) < 0) {
                return new Match(Code.PARTIAL, key, li, ri, fmt(li.amount()), fmt(ri.amount()), "Partial clearing (allowed)");
            }
            return new Match(Code.AMOUNT_MISMATCH, key, li, ri, fmt(li.amount()), fmt(ri.amount()),
                    "Amount differs by " + fmt(diff));
        }
        if (lifecycle != null && lifecycle.lateAfterDays != null && li.date() != null && ri.date() != null
                && ChronoUnit.DAYS.between(li.date(), ri.date()) > lifecycle.lateAfterDays) {
            return new Match(Code.LATE, key, li, ri, "within " + lifecycle.lateAfterDays + " days",
                    ChronoUnit.DAYS.between(li.date(), ri.date()) + " days", "Late presentment");
        }
        return new Match(Code.MATCHED, key, li, ri, null, null, null);
    }

    private boolean sumWithinLeft(Item li, List<Item> rs) {
        if (li.amount() == null) return false;
        BigDecimal sum = BigDecimal.ZERO;
        for (Item ri : rs) {
            if (ri.amount() == null || !Objects.equals(ri.currency(), li.currency())) return false;
            sum = sum.add(ri.amount());
        }
        return sum.compareTo(li.amount().add(tolerance)) <= 0;
    }

    private Map<String, List<Item>> group(List<Item> items, Map<String, BigDecimal> totals, boolean left, Result res) {
        Map<String, List<Item>> out = new LinkedHashMap<>();
        for (Item i : items) {
            out.computeIfAbsent(i.key(), k -> new ArrayList<>()).add(i);
            if (i.amount() != null) {
                totals.merge(i.currency() == null ? "(missing)" : i.currency(), i.amount(), BigDecimal::add);
                if (i.drCr() != null) {
                    List<String> dv = left ? debitValuesLeft : debitValuesRight;
                    List<String> cv = left ? creditValuesLeft : creditValuesRight;
                    if (dv.contains(i.drCr())) {
                        if (left) res.leftDebit = res.leftDebit.add(i.amount()); else res.rightDebit = res.rightDebit.add(i.amount());
                    } else if (cv.contains(i.drCr())) {
                        if (left) res.leftCredit = res.leftCredit.add(i.amount()); else res.rightCredit = res.rightCredit.add(i.amount());
                    }
                }
            }
        }
        return out;
    }

    private static String fmt(BigDecimal b) {
        return b == null ? "null" : MoneyReader.format(b);
    }
}
