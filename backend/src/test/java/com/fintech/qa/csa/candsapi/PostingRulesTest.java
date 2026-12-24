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
        assertEquals(List.of("PC", "PU"), rules.platforms().stream().map(p -> p.code).toList());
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
        assertNull(rules.match("Approved Transaction"));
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
        assertTrue(rules.postsTo("Sundry Suspense Merchant Acquiring", "Approved Transaction", "DEBIT"));
        assertTrue(rules.postsTo("Sundry Suspense Merchant Acquiring", "Purchase/Sale Transactions - Outgoing", "CREDIT"));
        assertFalse(rules.postsTo("Sundry Suspense Merchant Acquiring", "Approved Transaction", "CREDIT"));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> find(PostingRules.Tally t, String tt) {
        return t.view(rules.platforms()).stream()
                .flatMap(p -> ((List<Map<String, Object>>) p.get("rules")).stream())
                .filter(r -> tt.equals(r.get("ttCode"))).findFirst().orElseThrow();
    }
}
