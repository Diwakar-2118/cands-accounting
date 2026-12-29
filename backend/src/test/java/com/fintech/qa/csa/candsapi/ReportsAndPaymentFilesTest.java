package com.fintech.qa.csa.candsapi;

import com.fintech.qa.csa.candsapi.SchemeFilesService.FileRow;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Rows as returned by /api/clearing/getallfiles with file_flag REPORTS and PAYMENT_FILES (F12 captures, 2026-12-28). */
class ReportsAndPaymentFilesTest {

    private static FileRow rep(String name, String at) {
        return new FileRow("r" + name.hashCode(), name, at, "Successfully Processed", "REPORTS", at.substring(11, 16).replace(':', '_'), "ACQURING");
    }

    @Test
    void reportNamesGiveTypeDateAndTime() {
        ReportsService.Named a = ReportsService.parse("MerchantSettlement_28122026_093309.csv");
        assertEquals("MerchantSettlement", a.type());
        assertEquals(LocalDate.parse("2026-12-28"), a.date());
        assertEquals(LocalTime.parse("09:33:09"), a.time());
        assertEquals("VISA_OUTGOING_SUMMARY", ReportsService.parse("VISA_OUTGOING_SUMMARY_28122026_093119345.csv").type());
        ReportsService.Named c = ReportsService.parse("26362_09_32_EOD_OUTGOING_REPORT.csv");
        assertEquals("EOD_OUTGOING_REPORT", c.type());
        assertEquals(LocalDate.parse("2026-12-28"), c.date());
        ReportsService.Named jv = ReportsService.parse("TC_JV_MC_INTL_221226.csv");
        assertEquals("TC_JV_MC_INTL", jv.type());
        assertEquals(LocalDate.parse("2026-12-22"), jv.date());
    }

    @Test
    @SuppressWarnings("unchecked")
    void visaReportNotNeededWhenTheVisaFileCarriedNoSales() {
        List<FileRow> files = List.of(new FileRow("f", "2636009_31CARDINTVISA_001.txt", "2026-12-26T09:31:15.9",
                "OUTGOINGFILE_GENERATED_SUCCESSFULLY", "OUTGOING_VISA", "09_31", "ACQURING"));
        Map<String, Object> r = ReportsService.check(List.of(), files, LocalDate.parse("2026-12-26"), LocalDate.parse("2026-12-26"),
                LocalDateTime.parse("2026-12-28T10:00:00"), Map.of(LocalDate.parse("2026-12-26"), Map.of("OUTGOING_VISA", 0L)));
        assertEquals(0L, ((Map<String, Object>) r.get("summary")).get("missing"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void dailyReportMissingAndOutgoingReportNeedsAFile() {
        List<FileRow> reports = new ArrayList<>();
        // TAX_BREAKUP every day 2026-12-08 .. 2026-12-27 except the 26th
        for (LocalDate d = LocalDate.parse("2026-12-08"); !d.isAfter(LocalDate.parse("2026-12-27")); d = d.plusDays(1)) {
            if (d.getDayOfMonth() == 26) continue;
            String dmy = String.format("%02d%02d%d", d.getDayOfMonth(), d.getMonthValue(), d.getYear());
            reports.add(rep("TAX_BREAKUP_" + dmy + "_093300.csv", d + "T09:33:00.38"));
        }
        reports.add(rep("VISA_OUTGOING_SUMMARY_27122026_093119345.csv", "2026-12-27T09:31:19.462"));
        List<FileRow> files = List.of(); // no outgoing scheme file on the 27th
        Map<String, Object> r = ReportsService.check(reports, files, LocalDate.parse("2026-12-22"), LocalDate.parse("2026-12-27"),
                LocalDateTime.parse("2026-12-28T10:00:00"));
        Map<String, Object> s = (Map<String, Object>) r.get("summary");
        assertEquals(1L, s.get("missing"));    // TAX_BREAKUP on the 26th
        assertEquals(1L, s.get("failed"));     // Visa outgoing report without a Visa outgoing file
    }

    @Test
    @SuppressWarnings("unchecked")
    void paymentFilesPairWithAdviceAndPayouts() {
        PaymentFilesService.Named n = PaymentFilesService.parse("PaymentFile-813339137149870-D-2026-12-28_11-00-26.csv");
        assertEquals("PAYMENT_FILE", n.kind());
        assertEquals("813339137149870", n.merchant());
        assertEquals("DEBIT", n.direction());
        assertEquals("CREDIT", PaymentFilesService.parse("payadv-467323181243693-TXN1POSTCREDIT-2026-12-28_11-00-26.csv").direction());

        String ok = "OUTGOINGFILE_GENERATED_SUCCESSFULLY";
        String mid = "813339137149870";
        List<FileRow> rows = List.of(
                new FileRow("1", "PaymentFile-" + mid + "-D-2026-12-28_11-00-26.csv", "2026-12-28T11:00:34.123", ok, "OUTGOING_PAYMENTS", "11_00", "ACQURING"),
                new FileRow("2", "payadv-" + mid + "-TXN1POSTDEBIT-2026-12-28_11-00-26.csv", "2026-12-28T11:00:35.852", ok, "OUTGOING_PAYMENTS", "11_00", "ACQURING"),
                new FileRow("3", "PaymentFile-" + mid + "-D-2026-12-28_11-15-20.csv", "2026-12-28T11:15:27.533", ok, "OUTGOING_PAYMENTS", "11_15", "ACQURING"));
        List<PaymentFilesService.Txn> txns = List.of(
                // yesterday's sale released in the 09:00 batch → 11:00 file and the advice
                txn("a", mid, "DEBIT", "2026-12-27T15:00:00", "2026-12-28T09:00:00", "COMPLETED", "500.00"),
                // released 11:05 → the 11:15 file, not the 11:00 one
                txn("b", mid, "DEBIT", "2026-12-28T11:04:00", "2026-12-28T11:05:00", "COMPLETED", "20.00"),
                // released and completed with no file
                txn("c", "111863349529177", "CREDIT", "2026-12-28T13:44:00", "2026-12-28T13:45:00", "COMPLETED", "10.00"));
        Map<String, Object> r = PaymentFilesService.check(rows, txns, LocalDate.parse("2026-12-28"), LocalDate.parse("2026-12-28"),
                LocalDateTime.parse("2026-12-28T20:00:00"));
        List<Map<String, Object>> f = (List<Map<String, Object>>) r.get("files");
        assertEquals(List.of("OK", "OK", "OK"), f.stream().map(x -> x.get("status")).toList());
        assertEquals(List.of(1, 1, 1), f.stream().map(x -> x.get("txnCount")).toList());   // 11:15 file, advice, 11:00 file
        assertEquals("20.00", f.get(0).get("txnAmount"));
        Map<String, Object> s = (Map<String, Object>) r.get("summary");
        assertEquals(0L, s.get("unmatched"));
        assertEquals(1, s.get("payoutsWithoutFile"));
    }

    private static PaymentFilesService.Txn txn(String id, String mid, String side, String sale, String released, String status, String net) {
        return new PaymentFilesService.Txn(id, "rrn" + id, mid, "M", side, LocalDateTime.parse(sale), LocalDateTime.parse(released),
                status, new java.math.BigDecimal(net));
    }

    @Test
    @SuppressWarnings("unchecked")
    void dailyBankFilesOnWorkingDays() {
        assertEquals(LocalDate.parse("2026-12-28"), PaymentFilesService.parse("281226_GEFU.txt").date());
        assertEquals("YESBANK_REPORT", PaymentFilesService.parse("PAYMENT_REPORT_YESBANK_TOUCANS_28122026.csv").kind());
        assertEquals(LocalDateTime.parse("2026-12-28T09:31:00"), PaymentFilesService.parse("SMART_PAY_BDF2612280931174322896.csv").at());
        assertEquals("SMART_PAY_BDF_SUMMARY", PaymentFilesService.parse("SMART_PAY_BDF_SUMMARY_2612280931174322896.csv").kind());

        String ok = "OUTGOINGFILE_GENERATED_SUCCESSFULLY";
        List<FileRow> rows = List.of(   // Wednesday 23-12 nothing; Thursday 24-12 complete; 25-12 Christmas and Saturday 26-12 (4th) nothing
                new FileRow("1", "241226_GEFU.txt", "2026-12-24T09:31:50.01", ok, "OUTGOING_PAYMENTS", "09_31", "ACQURING"),
                new FileRow("2", "PAYMENT_REPORT_YESBANK_TOUCANS_24122026.csv", "2026-12-24T09:31:53.053", ok, "OUTGOING_PAYMENTS", "09_31", "ACQURING"),
                new FileRow("3", "SMART_PAY_BDF2612240932174322896.csv", "2026-12-24T09:32:10.594", ok, "OUTGOING_PAYMENTS", "09_32", "ACQURING"),
                new FileRow("4", "SMART_PAY_BDF_SUMMARY_2612240932174322896.csv", "2026-12-24T09:32:12.109", ok, "OUTGOING_PAYMENTS", "09_32", "ACQURING"));
        Map<String, Object> r = PaymentFilesService.check(rows, List.of(), LocalDate.parse("2026-12-23"), LocalDate.parse("2026-12-26"),
                LocalDateTime.parse("2026-12-28T20:00:00"));
        Map<String, Object> s = (Map<String, Object>) r.get("summary");
        assertEquals(0L, s.get("failed"));
        assertEquals(4L, s.get("dailyMissing"));   // the four files on 23-12 only: 25-12 is a bank holiday, 26-12 the 4th Saturday
        BankCalendar cal = BankCalendar.load();
        assertEquals(true, cal.bankDay(LocalDate.parse("2026-12-19")));    // 3rd Saturday
        assertEquals(false, cal.bankDay(LocalDate.parse("2026-12-12")));   // 2nd Saturday
        assertEquals("Christmas", cal.closed(LocalDate.parse("2026-12-25")));
    }
}
