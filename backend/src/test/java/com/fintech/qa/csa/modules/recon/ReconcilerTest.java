package com.fintech.qa.csa.modules.recon;

import com.fintech.qa.csa.config.PlatformConfig.LifecycleRules;
import com.fintech.qa.csa.modules.recon.Reconciler.Code;
import com.fintech.qa.csa.modules.recon.Reconciler.Item;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ReconcilerTest {

    private static final LocalDate BD = LocalDate.of(2026, 12, 2);

    private static Item i(String key, String amt, String ccy) {
        return i(key, amt, ccy, null, BD);
    }

    private static Item i(String key, String amt, String ccy, String type, LocalDate date) {
        return new Item(key, amt == null ? null : new BigDecimal(amt), ccy, type, date, null, "c", key, key, "PayU", "UPI");
    }

    @Test
    void classifiesAllCoreOutcomesWithIndependentTotals() {
        List<Item> left = List.of(i("A", "10.00", "INR"), i("B", "20.00", "INR"), i("C", "30.00", "INR"), i("C", "30.00", "INR"),
                i("D", "40.00", "INR"), i("E", "50.00", "INR"), i("F", null, "INR"));
        List<Item> right = List.of(i("A", "10.0", "INR"), i("B", "21.00", "INR"), i("C", "30.00", "INR"),
                i("E", "50.00", "USD"), i("F", "1", "INR"), i("G", "70.00", "INR"), i("G", "70.00", "INR"));
        Reconciler.Result r = new Reconciler(BigDecimal.ZERO, null).reconcile(left, right, BD);
        assertThat(r.count(Code.MATCHED)).isEqualTo(2);            // A (scale-insensitive), C
        assertThat(r.count(Code.AMOUNT_MISMATCH)).isEqualTo(1);    // B
        assertThat(r.count(Code.DUPLICATE_LEFT)).isEqualTo(1);     // C
        assertThat(r.count(Code.MISSING_IN_RIGHT)).isEqualTo(1);   // D
        assertThat(r.count(Code.CURRENCY_MISMATCH)).isEqualTo(1);  // E
        assertThat(r.count(Code.INVALID_AMOUNT)).isEqualTo(1);     // F
        assertThat(r.count(Code.MISSING_IN_LEFT)).isEqualTo(1);    // G
        assertThat(r.count(Code.DUPLICATE_RIGHT)).isEqualTo(1);    // G
        assertThat(r.leftCount).isEqualTo(7);
        assertThat(r.leftTotalByCcy.get("INR")).isEqualByComparingTo("180.00");
        assertThat(r.rightTotalByCcy.get("INR")).isEqualByComparingTo("202.00");
        assertThat(r.rightTotalByCcy.get("USD")).isEqualByComparingTo("50.00");
    }

    @Test
    void toleranceIsRespected() {
        Reconciler.Result r = new Reconciler(new BigDecimal("0.01"), null)
                .reconcile(List.of(i("A", "10.00", "INR")), List.of(i("A", "10.01", "INR")), BD);
        assertThat(r.count(Code.MATCHED)).isEqualTo(1);
    }

    @Test
    void lifecycleEventsAreNotDefects() {
        LifecycleRules lc = new LifecycleRules();
        lc.partialAllowed = true;
        lc.reversalTypeValues.add("REVERSAL");
        lc.refundTypeValues.add("REFUND");
        lc.pendingWithinDays = 2;
        lc.lateAfterDays = 3;
        List<Item> auth = List.of(
                i("P", "100", "INR"),                                   // partial single
                i("M", "100", "INR"),                                   // multiple partials summing below auth
                i("R", "100", "INR", "REVERSAL", BD.minusDays(10)),     // reversal, no clearing
                i("N", "100", "INR", null, BD.minusDays(1)),            // young, no clearing → pending
                i("O", "100", "INR", null, BD.minusDays(5)),            // old, no clearing → missing
                i("L", "100", "INR", null, BD.minusDays(10)));          // late presentment
        List<Item> clr = List.of(
                i("P", "60", "INR"),
                i("M", "40", "INR"), i("M", "50", "INR"),
                i("L", "100", "INR", null, BD),
                i("X", "5", "INR", "REFUND", BD));                      // refund without original
        Reconciler.Result r = new Reconciler(BigDecimal.ZERO, lc).reconcile(auth, clr, BD);
        assertThat(r.count(Code.PARTIAL)).isEqualTo(3);
        assertThat(r.count(Code.REVERSED)).isEqualTo(1);
        assertThat(r.count(Code.PENDING)).isEqualTo(1);
        assertThat(r.count(Code.MISSING_IN_RIGHT)).isEqualTo(1);
        assertThat(r.count(Code.LATE)).isEqualTo(1);
        assertThat(r.count(Code.REFUND)).isEqualTo(1);
        assertThat(r.count(Code.DUPLICATE_RIGHT)).isZero();
    }

    @Test
    void overClearingIsStillADefectWhenPartialAllowed() {
        LifecycleRules lc = new LifecycleRules();
        lc.partialAllowed = true;
        Reconciler.Result r = new Reconciler(BigDecimal.ZERO, lc).reconcile(List.of(i("A", "100", "INR")),
                List.of(i("A", "100", "INR"), i("A", "100", "INR")), BD);
        assertThat(r.count(Code.DUPLICATE_RIGHT)).isEqualTo(1);
        Reconciler.Result over = new Reconciler(BigDecimal.ZERO, lc).reconcile(List.of(i("A", "100", "INR")),
                List.of(i("A", "101", "INR")), BD);
        assertThat(over.count(Code.AMOUNT_MISMATCH)).isEqualTo(1);
    }

    @Test
    void debitAndCreditTotals() {
        Item d = new Item("A", new BigDecimal("10"), "INR", null, BD, "DR", "c", "1", "A", null, null);
        Item c = new Item("B", new BigDecimal("4"), "INR", null, BD, "CR", "c", "2", "B", null, null);
        Reconciler.Result r = new Reconciler(BigDecimal.ZERO, null, List.of("DR"), List.of("CR"), List.of(), List.of())
                .reconcile(List.of(d, c), List.of(), BD);
        assertThat(r.leftDebit).isEqualByComparingTo("10");
        assertThat(r.leftCredit).isEqualByComparingTo("4");
    }
}
