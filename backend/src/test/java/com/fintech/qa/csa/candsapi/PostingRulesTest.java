package com.fintech.qa.csa.candsapi;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class PostingRulesTest {

    private final PostingRules rules = new PostingRules();

    @Test
    void loadsBothTablesAsSupplied() {
        assertEquals(List.of("PC", "PU", "SP", "UPI", "NB", "DISPUTES", "RR", "JV"), rules.platforms().stream().map(p -> p.code).toList());
        assertEquals(15, rules.platforms().get(0).rules.size());
        assertEquals(19, rules.platforms().get(1).rules.size());
        PostingRules.Rule pu1 = rules.match("PU Transaction Completed");
        assertEquals("PU001", pu1.ttCode);
        assertEquals("Sundry Suspense Merchant Acquiring_PU", pu1.ledgerFor("DEBIT"));
        assertEquals("Sundry Suspense Merchant Payable_PU", pu1.ledgerFor("CREDIT"));
    }

    @Test
    void matchesIgnoringDashStyleSpacesAndCase() {
        assertEquals("PC008", rules.match("PC Revenue — Platform Fee").ttCode);
        assertEquals("PC008", rules.match("pc revenue - platform  fee").ttCode);
        assertNull(rules.match("BDF Revenue Recognition"));
    }

    @Test
    void oneLeggedRulesBalanceWithTheRuleAbove() {
        assertEquals("PC007", rules.match("PC Revenue — Output GST").group);
        assertEquals("PU003", rules.match("PU Settlement — GST Receivable").group);
        assertEquals("PU018", rules.match("PU PayU Charges — GST").group);
        assertEquals("PC015", rules.match("PC Refund Case 1 — Refund Confirmed").group);
    }

    @Test
    void checksSideAndGroupBalance() {
        PostingRules.Rule fee = rules.match("PU Revenue — Platform Fee");
        assertEquals("OK", PostingRules.check(fee, "CREDIT"));
        assertEquals("WRONG_SIDE", PostingRules.check(fee, "DEBIT"));
        assertEquals("RULE_INCOMPLETE", PostingRules.check(rules.match("PC Refund Case 1 — Refund Confirmed"), "CREDIT"));

        PostingRules.Tally t = new PostingRules.Tally();
        t.add(rules.match("PU Revenue — Merchant Payable"), "DEBIT", new BigDecimal("118"));
        t.add(rules.match("PU Revenue — Merchant Payable"), "CREDIT", new BigDecimal("100"));
        t.add(fee, "CREDIT", new BigDecimal("15"));
        t.add(rules.match("PU Revenue — Tax Collection"), "CREDIT", new BigDecimal("3"));
        Map<String, Object> pu006 = find(t, "PU006");
        assertEquals("BALANCED", pu006.get("status"));
        assertEquals("0", pu006.get("groupDifference"));
        assertEquals("NOT_POSTED", find(t, "PU001").get("status"));

        t.add(fee, "DEBIT", new BigDecimal("1"));
        assertEquals("WRONG_SIDE", find(t, "PU007").get("status"));
        assertEquals("UNBALANCED", find(t, "PU006").get("status"));
    }

    @Test
    void ledgerMembershipComesFromRulesAndLedgerList() {
        assertTrue(rules.ledgers().contains("Sundry Suspense Merchant Acquiring_PU"));
        assertTrue(rules.postsTo("Sundry Suspense Merchant Acquiring_PU", "PU Transaction Completed", "DEBIT"));
        assertTrue(rules.postsTo("Sundry Suspense Merchant Acquiring_PU", "PU Transaction Void", "CREDIT"));
        assertFalse(rules.postsTo("Sundry Suspense Merchant Acquiring_PU", "PU Transaction Completed", "CREDIT"));
        assertTrue(rules.postsTo("Sundry Suspense_Merchant Acquiring", "Approved Transaction", "DEBIT"));
        assertTrue(rules.postsTo("Sundry Suspense_Merchant Acquiring", "Purchase/Sale Transactions - Outgoing", "CREDIT"));
        assertTrue(rules.postsTo("Sundry Suspense_Merchant Acquiring", "Void", "CREDIT"));
        assertFalse(rules.postsTo("Sundry Suspense_Merchant Acquiring", "Approved Transaction", "CREDIT"));
        // "A / B" cells are two ledgers
        assertTrue(rules.postsTo("Tax Collection", "Instant Settlement Fee (paid with Payment batch)", "CREDIT"));
        assertTrue(rules.postsTo("MCA Instant Settlement Fee", "Instant Settlement Fee (paid with Payment batch)", "CREDIT"));
    }

    /** Descriptions exactly as UAT posted them on 2026-12-22..28 map to the TT codes of the 2026-12-29 tables. */
    @Test
    void smartPayTablesMatchPostedDescriptions() {
        Map<String, String> posted = Map.ofEntries(
                Map.entry("Approved Transaction", "TT01"), Map.entry("Void", "TT02"), Map.entry("Refund", "TT03"),
                Map.entry("Hold Transcation Release", "TT05"), Map.entry("Hold Transcation Release_MDR", "TT65"),
                Map.entry("Payment-Consolidated(T+N)", "TT06"), Map.entry("Payment-Consolidated-MDR", "TT58"),
                Map.entry("Payment-Consolidated-TAX", "TT59"), Map.entry("Purchase/Sale Transactions - Outgoing", "TT09"),
                Map.entry("Refund Transcation Processed - Outgoing", "TT10"),
                Map.entry("Purchase/Sale Transcations Settled - Incoming", "TT16"),
                Map.entry("Interchange fee against the purchase txn settled - Incoming", "TT19"),
                Map.entry("Fee charged by network", "TT21"), Map.entry("Member Fund Disbursement - Incoming", "TT28"),
                Map.entry("Approved transactions_UPI", "TT67"), Map.entry("Escrow MPR BDF", "TT70"),
                Map.entry("Escrow Fee MPR BDF", "TT71"), Map.entry("Escrow Tax MPR BDF", "TT72"),
                Map.entry("Merchant Roling Reserve", "TT93"), Map.entry("Interchange Fee_JV", "TT95"));
        posted.forEach((d, tt) -> assertEquals(tt, rules.match(d).ttCode, d));
        assertEquals("TT05", rules.match("Hold Transcation Release_MDR").group);
        assertEquals("TT06", rules.match("Payment-Consolidated-TAX").group);
        assertEquals("TT70", rules.match("Escrow Tax MPR BDF").group);
    }

    @Test
    void sharedCategoryNamesPickTheRuleForTheSide() {
        assertEquals("TT13", rules.match("Member Fund Collection - Outgoing").ttCode);
        assertEquals("TT27", rules.match("Member Fund Collection - Incoming").ttCode);
        assertEquals("TT11", rules.match("Credit Adjustment", "CREDIT").ttCode);
        assertEquals("TT31", rules.match("Credit Adjustment", "DEBIT").ttCode);
        assertEquals(4, rules.matches("Credit Adjustment").size());

        PostingRules.Tally t = new PostingRules.Tally();
        t.add(rules.match("Fee charged by network"), "DEBIT", new BigDecimal("99"));
        assertEquals("POSTED", find(t, "TT21").get("status"));   // one-legged, nothing to balance against
        t.add(rules.match("Payment-Consolidated(T+N)"), "DEBIT", new BigDecimal("1000"));
        t.add(rules.match("Payment-Consolidated(T+N)"), "CREDIT", new BigDecimal("980"));
        t.add(rules.match("Payment-Consolidated-MDR"), "CREDIT", new BigDecimal("17"));
        t.add(rules.match("Payment-Consolidated-TAX"), "CREDIT", new BigDecimal("3"));
        assertEquals("BALANCED", find(t, "TT06").get("status"));
        assertEquals("BALANCED", find(t, "TT59").get("status"));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> find(PostingRules.Tally t, String tt) {
        return t.view(rules.platforms()).stream()
                .flatMap(p -> ((List<Map<String, Object>>) p.get("rules")).stream())
                .filter(r -> tt.equals(r.get("ttCode"))).findFirst().orElseThrow();
    }
}
