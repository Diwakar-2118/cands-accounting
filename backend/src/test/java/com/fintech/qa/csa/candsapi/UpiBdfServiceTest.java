package com.fintech.qa.csa.candsapi;

import com.fintech.qa.csa.candsapi.UpiBdfService.BdfRow;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Rows as returned by /api/upi-summary-bdf/getall (F12 capture, 2026-12-28). */
class UpiBdfServiceTest {

    @Test
    void copiesShareTheReportAndNameDateIsRead() {
        assertEquals("560552-Merchant_Payout_Report_3201_STID_8401_27-August-2026_12.59.csv",
                UpiBdfService.base("560552-Merchant_Payout_Report_3201_STID_8401_27-August-2026_12.59 2.csv"));
        assertEquals(UpiBdfService.base("1596412-Merchant_Payout_Report_3201_STID_8401_23-Jun-2026_11.06_MANDATE.csv"),
                UpiBdfService.base("1596412-Merchant_Payout_Report_3201_STID_8401_23-Jun-2026_11.06_MANDATE 7.csv"));
        assertEquals(2, UpiBdfService.copyNumber("x_12-August-2026_10 2.csv"));
        assertEquals(LocalDate.parse("2026-12-22"), UpiBdfService.nameDate("560552-Merchant_Payout_Report_3201_STID_8401_22-December-2026_10.53 1.csv"));
        assertEquals(LocalDate.parse("2026-06-23"), UpiBdfService.nameDate("1596412-Merchant_Payout_Report_3201_STID_8401_23-Jun-2026_11.06_MANDATE.csv"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void checks() {
        List<BdfRow> rows = List.of(
                new BdfRow("1", "560552-Merchant_Payout_Report_3201_STID_8401_22-December-2026_10.53 1.csv", "2026-12-22", "2026-12-22T16:58:42.09", true),
                new BdfRow("2", "560552-Merchant_Payout_Report_3201_STID_8401_27-August-2026_12.59 2.csv", "2026-08-27", "2026-08-27T16:35:30.249", true),
                new BdfRow("3", "560552-Merchant_Payout_Report_3201_STID_8401_27-August-2026_12.59 1.csv", "2026-08-27", "2026-08-27T14:47:32.038", true),
                new BdfRow("4", "x_01-Sep-2026_10.csv", "2026-09-01", "2026-09-02T00:10:00", false));
        Map<String, Object> r = UpiBdfService.check(rows, null, null);
        Map<String, Object> s = (Map<String, Object>) r.get("summary");
        assertEquals(3L, s.get("bdfGenerated"));
        assertEquals(1L, s.get("bdfNotGenerated"));
        assertEquals(1L, s.get("processedOtherDay"));
        assertEquals(2L, s.get("repeated"));
        List<Map<String, Object>> f = (List<Map<String, Object>>) r.get("files");
        assertEquals(List.of("OK", "REPEATED", "REPEATED", "NOT_GENERATED"), f.stream().map(x -> x.get("status")).toList());
        assertEquals(1, ((Map<String, Object>) UpiBdfService.check(rows, LocalDate.parse("2026-12-01"), null).get("summary")).get("files"));
    }
}
