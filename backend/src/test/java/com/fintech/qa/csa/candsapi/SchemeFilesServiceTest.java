package com.fintech.qa.csa.candsapi;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fintech.qa.csa.candsapi.SchemeFilesService.FileRow;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Rows as returned by /api/clearing/getallfiles and the C&S search (F12 capture, Scheme Files screen, 2026-12-28). */
class SchemeFilesServiceTest {

    private final SchemeFilesService.Plan plan = SchemeFilesService.load(new ClassPathResource("cands/scheme-files.yml"));

    private static FileRow out(String name, String at, String flag) {
        return new FileRow("x", name, at, "OUTGOINGFILE_GENERATED_SUCCESSFULLY", flag, at.substring(11, 16).replace(':', '_'), "ACQURING");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> item(Map<String, Object> r, String day, String id) {
        List<Map<String, Object>> days = (List<Map<String, Object>>) r.get("days");
        Map<String, Object> d = days.stream().filter(x -> day.equals(x.get("date"))).findFirst().orElseThrow();
        return ((List<Map<String, Object>>) d.get("items")).stream().filter(i -> id.equals(i.get("id"))).findFirst().orElseThrow();
    }

    @Test
    void onlyPresentmentSuccessSalesCountPerFileGroup() throws Exception {
        ObjectMapper m = new ObjectMapper();
        List<JsonNode> txns = List.of(
                m.readTree("{\"fileFlag\":\"CARDINTVISA\",\"lifeCycleStatus\":\"PRESENTMENT\",\"txnStatus\":\"SUCCESS\",\"salesDateTime\":\"2026-12-23T10:20:00\"}"),
                m.readTree("{\"fileFlag\":\"CARDINTVISA\",\"lifeCycleStatus\":\"PRESENTMENT\",\"txnStatus\":\"PREAUTH_REQUESTED\",\"salesDateTime\":\"2026-12-23T13:05:00\"}"),
                m.readTree("{\"fileFlag\":\"CARDINTVISA\",\"lifeCycleStatus\":\"VOID\",\"salesDateTime\":\"2026-12-23T12:40:00\"}"),
                m.readTree("{\"fileFlag\":\"CARDINTMASTER\",\"lifeCycleStatus\":\"PRESENTMENT\",\"txnStatus\":\"SUCCESS\",\"salesDateTime\":\"2026-12-23T09:00:00\"}"));
        Map<LocalDate, Map<String, Long>> e = SchemeFilesService.eligible(plan.transactions, txns);
        assertEquals(Map.of("CARDINTVISA", 1L, "CARDINTMASTER", 1L), e.get(LocalDate.parse("2026-12-23")));
    }

    @Test
    @SuppressWarnings("unchecked")
    void mastercardIsNeededOnlyWhenThereWereSalesTheDayBefore() {
        List<FileRow> files = List.of(
                out("2636009_31CARDINTMASTER_01.ipm", "2026-12-26T09:31:19.3", "OUTGOING_MC"),
                out("2636009_31CARDINTMASTER_01.blk", "2026-12-26T09:31:19.4", "OUTGOING_MC"),
                out("2636009_31CARDINTVISA_001.txt", "2026-12-26T09:31:15.9", "OUTGOING_VISA"),
                out("2636109_31CARDINTVISA_001.txt", "2026-12-27T09:31:10.1", "OUTGOING_VISA"));
        // sales: 25-12 MC 5, Visa 0; 26-12 MC 0, Visa 1 (as read from C&S on 2026-12-28)
        Map<LocalDate, Map<String, Long>> sales = Map.of(
                LocalDate.parse("2026-12-25"), Map.of("CARDINTMASTER", 5L),
                LocalDate.parse("2026-12-26"), Map.of("CARDINTVISA", 1L, "CARDDOMONUSVISA", 3L));
        Map<String, Object> r = SchemeFilesService.check(plan, files, LocalDate.parse("2026-12-26"), LocalDate.parse("2026-12-27"),
                LocalDateTime.parse("2026-12-28T10:00:00"), sales);
        assertEquals("GENERATED", item(r, "2026-12-26", "MC-INT-IPM").get("status"));
        assertEquals("GENERATED", item(r, "2026-12-26", "VISA-TXT").get("status"));      // Visa is daily, even with no sales
        assertEquals("NOT_NEEDED", item(r, "2026-12-27", "MC-INT-IPM").get("status"));   // no MC sales on 26-12
        assertEquals("NOT_NEEDED", item(r, "2026-12-27", "MC-DOMOFFUS-IPM").get("status"));
        assertEquals(1L, item(r, "2026-12-27", "VISA-TXT").get("transactions"));
        Map<String, Object> s = (Map<String, Object>) r.get("summary");
        assertEquals(0L, s.get("missing"));
        List<Map<String, Object>> days = (List<Map<String, Object>>) r.get("days");
        assertEquals(Map.of("CARDDOMONUSVISA", 3L), days.get(0).get("otherGroups"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void mastercardMissingWhenSalesExist() {
        Map<LocalDate, Map<String, Long>> sales = Map.of(LocalDate.parse("2026-12-20"), Map.of("CARDINTMASTER", 4L));
        Map<String, Object> r = SchemeFilesService.check(plan,
                List.of(out("2635609_31CARDINTVISA_001.txt", "2026-12-21T09:31:10.1", "OUTGOING_VISA")),
                LocalDate.parse("2026-12-21"), LocalDate.parse("2026-12-21"), LocalDateTime.parse("2026-12-28T10:00:00"), sales);
        assertEquals("MISSING", item(r, "2026-12-21", "MC-INT-IPM").get("status"));
        assertEquals(4L, item(r, "2026-12-21", "MC-INT-IPM").get("transactions"));
        assertEquals(2L, ((Map<String, Object>) r.get("summary")).get("missing"));      // .ipm and .blk
    }

    @Test
    @SuppressWarnings("unchecked")
    void wrongStatusMissingPairAndNameTimeFail() {
        List<FileRow> files = List.of(
                new FileRow("a", "2636209_31CARDINTMASTER_01.ipm", "2026-12-28T09:45:00", "OUTGOINGFILE_FAILED", "OUTGOING_MC", "09_45", "ACQURING"),
                out("2636209_31CARDDOMOFFUSMASTER_02.ipm", "2026-12-28T09:31:02", "OUTGOING_MC"),
                out("2636209_31SOMETHINGELSE.txt", "2026-12-28T09:31:02", "OUTGOING_VISA"));
        Map<String, Object> r = SchemeFilesService.check(plan, files, LocalDate.parse("2026-12-28"), LocalDate.parse("2026-12-28"),
                LocalDateTime.parse("2026-12-28T12:00:00"));
        List<Map<String, Object>> f = (List<Map<String, Object>>) r.get("files");
        Map<String, Object> ipm = f.stream().filter(x -> "2636209_31CARDINTMASTER_01.ipm".equals(x.get("fileName"))).findFirst().orElseThrow();
        assertEquals("FAILED", ipm.get("status"));
        List<Map<String, Object>> checks = (List<Map<String, Object>>) ipm.get("checks");
        assertEquals(List.of(false, true, false, false), checks.stream().map(c -> c.get("ok")).toList());   // STATUS FLAG NAME_TIME PAIR
        Map<String, Object> s = (Map<String, Object>) r.get("summary");
        assertEquals(1L, s.get("unexpected"));
        assertEquals(3L, s.get("pending"));     // MC .blk, Visa, DOMOFFUS .blk not yet seen today (no sales counts given)
        assertEquals(2L, s.get("failed"));      // MC .ipm failed; DOMOFFUS .ipm lacks its .blk
        assertTrue(((List<?>) r.get("plan")).size() >= 5);
    }

    @Test
    @SuppressWarnings("unchecked")
    void defectsAgainstYesterdaysSalesBecomeBugs() {
        // 21-12: MC due (4 sales on 20-12) but missing; Visa generated. 22-12: MC generated with 0 MC sales on 21-12.
        Map<LocalDate, Map<String, Long>> sales = Map.of(LocalDate.parse("2026-12-20"), Map.of("CARDINTMASTER", 4L),
                LocalDate.parse("2026-12-21"), Map.of("CARDINTVISA", 2L));
        List<FileRow> files = List.of(
                out("2635509_31CARDINTVISA_001.txt", "2026-12-21T09:31:10.1", "OUTGOING_VISA"),
                out("2635609_31CARDINTMASTER_01.ipm", "2026-12-22T09:31:19.3", "OUTGOING_MC"),
                out("2635609_31CARDINTMASTER_01.blk", "2026-12-22T09:31:19.4", "OUTGOING_MC"),
                out("2635609_31CARDINTVISA_001.txt", "2026-12-22T09:31:10.1", "OUTGOING_VISA"));
        Map<String, Object> r = SchemeFilesService.check(plan, files, LocalDate.parse("2026-12-21"), LocalDate.parse("2026-12-22"),
                LocalDateTime.parse("2026-12-28T10:00:00"), sales);
        Map<String, Object> missing = (Map<String, Object>) item(r, "2026-12-21", "MC-INT-IPM").get("defect");
        assertEquals("SF-MISSING", missing.get("rule"));
        assertTrue(String.valueOf(missing.get("reason")).contains("4 eligible C&S sales on 2026-12-20"));
        assertEquals("SF-COUNT", ((Map<String, Object>) item(r, "2026-12-22", "MC-INT-IPM").get("defect")).get("rule"));
        assertEquals(null, item(r, "2026-12-22", "VISA-TXT").get("defect"));
        assertEquals(null, item(r, "2026-12-21", "VISA-TXT").get("defect"));      // Visa is daily: no sales is fine
        // without the sales read, nothing is judged
        Map<String, Object> noSales = SchemeFilesService.check(plan, files, LocalDate.parse("2026-12-21"), LocalDate.parse("2026-12-21"),
                LocalDateTime.parse("2026-12-28T10:00:00"));
        assertEquals(null, item(noSales, "2026-12-21", "MC-INT-IPM").get("defect"));
    }
}
