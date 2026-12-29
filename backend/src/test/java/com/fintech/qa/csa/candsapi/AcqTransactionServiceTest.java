package com.fintech.qa.csa.candsapi;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class AcqTransactionServiceTest {

    /** Shape of one txninitlogger record (values made up; masked card and IP fields included to prove they are dropped). */
    private static JsonNode acq() throws Exception {
        return new ObjectMapper().readTree("""
                {"amount1": 4508.0, "dateTime1": 1798529748640, "dateTime2": 1798529749572, "text2": "T1", "text4": "M1",
                 "text5": "R1", "text6": "PG", "text7": "REF", "text11": "INR", "text12": "529000", "text13": "00",
                 "text14": "AUTH", "text15": "9999****0000", "text16": "MC", "text17": "SmartPay", "text9": "192.0.2.1",
                 "id": "txn_init_logger-1"}""");
    }

    private static Map<String, Object> cs(String status, String amount) {
        return Map.ofEntries(Map.entry("rrn", "R1"), Map.entry("amount", amount), Map.entry("currency", "INR"),
                Map.entry("authCode", "00"), Map.entry("merchantNumber", "M1"), Map.entry("terminalNumber", "T1"),
                Map.entry("schemeCode", "MC"), Map.entry("platformType", "SMART_PAY"), Map.entry("txnStatus", status),
                Map.entry("merchantName", "Orange Travels"), Map.entry("invoiceNumber", "INV1"));
    }

    private static String result(List<Map<String, Object>> checks, String name) {
        return (String) checks.stream().filter(c -> name.equals(c.get("check"))).findFirst().orElseThrow().get("result");
    }

    @Test
    void matchingRecordPassesEveryCheck() throws Exception {
        LocalDateTime sale = LocalDateTime.of(2026, 12, 29, 13, 5, 47);   // dateTime1 = 13:05:48 IST
        var checks = AcqTransactionService.acqChecks(cs("SUCCESS", "4508.00"), acq(), sale, List.of("SmartPay", "PayU"));
        checks.forEach(c -> assertEquals("MATCH", c.get("result"), String.valueOf(c.get("check"))));
    }

    @Test
    void mismatchesAreReported() throws Exception {
        LocalDateTime sale = LocalDateTime.of(2026, 12, 29, 14, 0, 0);
        var checks = AcqTransactionService.acqChecks(cs("FAILED", "4500"), acq(), sale, List.of("PayU"));
        assertEquals("MISMATCH", result(checks, "Amount"));
        assertEquals("MISMATCH", result(checks, "Status / response code"));
        assertEquals("MISMATCH", result(checks, "Time"));
        assertEquals("MISMATCH", result(checks, "Processor configured"));
        assertEquals("MATCH", result(checks, "Processor"));
    }

    @Test
    void viewLeavesOutCardAndCustomerData() throws Exception {
        String v = AcqTransactionService.acqView(acq()).toString();
        assertFalse(v.contains("9999"));
        assertFalse(v.contains("192.0.2.1"));
    }

    /** Shape of one swtterminalauthtracker record (made-up values). */
    private static JsonNode sw() throws Exception {
        return new ObjectMapper().readTree("""
                {"amount": 4508, "authResponseCode": "00", "cardNumber": "999999******0000", "invoiceNumber": "INV1",
                 "merchantName": "Orange Travels", "merchantNumber": "M1", "rrn": "R1", "saleDate": "2026-12-29",
                 "schemeCode": "MC", "terminalNumber": "T1", "terminalType": "PG", "transactionStatus": "APPROVED",
                 "txnCompleteDateTime": "2026-12-29T07:35:48.000Z", "txnType": "AUTH"}""");
    }

    @Test
    void switchRecordIsCompared() throws Exception {
        LocalDateTime sale = LocalDateTime.of(2026, 12, 29, 13, 5, 47);   // 07:35:48Z = 13:05:48 IST
        var ok = AcqTransactionService.switchChecks(cs("SUCCESS", "4508.00"), sw(), sale);
        ok.forEach(c -> assertEquals("MATCH", c.get("result"), String.valueOf(c.get("check"))));
        var bad = AcqTransactionService.switchChecks(cs("FAILED", "4508"), sw(), sale);
        assertEquals("MISMATCH", result(bad, "Switch status"));
        assertFalse(AcqTransactionService.switchView(sw()).toString().contains("9999"));
    }
}
