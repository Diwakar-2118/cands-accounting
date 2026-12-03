package com.fintech.qa.csa.demo;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoDatabase;
import org.bson.Document;
import org.bson.types.Decimal128;
import org.bson.types.ObjectId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.Predicate;

/**
 * DEMO PROFILE ONLY. Seeds a database named "synthetic_cs_demo" with SYNTHETIC data. Collection and field names are
 * prefixed "syn_" and are NOT assumptions about the real C&S schema. Defects are injected deliberately and recorded in
 * {@link #manifest()} so tests can verify the engines against independently known expected results.
 *
 * This class writes only to the synthetic demo database; the validation engines themselves never write to a source.
 */
@Component
@Profile("demo")
public class SyntheticDataSeeder {

    private static final Logger log = LoggerFactory.getLogger(SyntheticDataSeeder.class);
    public static final String DB = "synthetic_cs_demo";

    private static final String[] PROCESSORS = {"PayU", "SmartPay", "Airtel", "ICICI"};
    private static final String[] CATEGORIES = {"Cards", "Cards", "Cards", "UPI", "UPI", "UPI", "Netbanking", "BNPL", "EMI",
            "Wallets", "Fee & Others", "Cross Border", "Hold"};

    private final MongoClient client;
    private final LocalDate businessDate;
    private final Map<String, Map<String, Integer>> manifest = new LinkedHashMap<>();
    private final Random rnd = new Random(42);

    public SyntheticDataSeeder(MongoClient client, @Value("${platform.demo.business-date:}") String bd) {
        this.client = client;
        this.businessDate = bd == null || bd.isBlank() ? LocalDate.now(ZoneOffset.UTC).minusDays(1) : LocalDate.parse(bd);
        seed();
    }

    public LocalDate businessDate() {
        return businessDate;
    }

    /** module → ruleId → number of exceptions the engines must raise. */
    public Map<String, Map<String, Integer>> manifest() {
        return manifest;
    }

    private void expect(String module, String rule, int n) {
        manifest.computeIfAbsent(module, k -> new LinkedHashMap<>()).merge(rule, n, Integer::sum);
    }

    // -------------------------------------------------------------------------------------------------------------

    private void seed() {
        MongoDatabase db = client.getDatabase(DB);
        db.drop();
        List<Document> txns = new ArrayList<>();
        List<String> mids = new ArrayList<>();
        for (int i = 1; i <= 25; i++) mids.add(String.format("SYNM%06d", i));
        for (int i = 1; i <= 400; i++) txns.add(baseTxn(i, mids));

        Pools p = new Pools(txns, rnd);
        Predicate<Document> success = d -> "SUCCESS".equals(st(d, "txn"));
        Predicate<Document> card = d -> List.of("Cards", "Cross Border").contains(d.getString("category"));
        Predicate<Document> nonCardSettleable = success.and(card.negate())
                .and(d -> !List.of("Hold", "Fee & Others").contains(d.getString("category")));
        Predicate<Document> mcCard = success.and(card).and(d -> "MASTERCARD".equals(d.getString("paymentMethod")));
        Predicate<Document> visaCard = success.and(card).and(d -> "VISA".equals(d.getString("paymentMethod")));

        // ---- Module 1 defects
        List<Document> noTxnId = p.take(nonCardSettleable, 2);
        noTxnId.forEach(d -> d.put("txnId", null));
        expect("TRANSACTION", "TXN-001", 2);

        List<Document> dupSources = p.take(nonCardSettleable, 3);
        expect("TRANSACTION", "TXN-014", 3);

        p.take(nonCardSettleable, 4).forEach(d -> amounts(d).put("net", dec(bd(amounts(d), "net").add(BigDecimal.ONE))));
        expect("TRANSACTION", "TXN-006", 4);

        p.take(nonCardSettleable, 2).forEach(d -> status(d).put("settlement", "SETLED"));
        expect("TRANSACTION", "TXN-011", 2);

        p.take(d -> "Hold".equals(d.getString("category")) && success.test(d), 2).forEach(d -> status(d).put("settlement", "SETTLED"));
        expect("TRANSACTION", "TXN-017", 2);

        p.take(nonCardSettleable, 1).forEach(d -> amounts(d).put("gross", bd(amounts(d), "gross").doubleValue()));
        expect("TRANSACTION", "TXN-TYPE-AMOUNT", 1);

        p.take(success.and(card), 2).forEach(d -> d.put("rrn", null));
        expect("TRANSACTION", "TXN-002", 2);

        p.take(nonCardSettleable, 1).forEach(d -> d.put("processor", "UNLISTED_PROC"));
        expect("TRANSACTION", "TXN-007", 1);

        p.take(nonCardSettleable, 1).forEach(d -> merchant(d).put("name", "SYN Renamed Merchant"));
        expect("TRANSACTION", "TXN-004C", 1);

        // ---- Accounting defects (targets chosen before entries are generated)
        Set<Document> accMissing = p.set(nonCardSettleable, 3);
        Set<Document> accDup = p.set(nonCardSettleable, 2);
        Set<Document> accWrongDr = p.set(nonCardSettleable, 1);
        Set<Document> accWrongCrAmt = p.set(nonCardSettleable, 1);
        Set<Document> accWrongTt = p.set(nonCardSettleable, 1);
        Set<Document> accBadStatus = p.set(nonCardSettleable, 1);
        Set<Document> accIneligible = p.set(d -> "FAILED".equals(st(d, "txn")), 1);
        expect("ACCOUNTING", "ACC-MISSING", 4);
        expect("ACCOUNTING", "ACC-COUNT", 5);
        expect("ACCOUNTING", "ACC-DUPLICATE", 2);
        expect("ACCOUNTING", "ACC-DEBIT-LEDGER", 1);
        expect("ACCOUNTING", "ACC-CREDIT-AMOUNT", 1);
        expect("ACCOUNTING", "ACC-TTCODE", 1);
        expect("ACCOUNTING", "ACC-INELIGIBLE", 1);
        expect("ACCOUNTING", "ACC-STATUS", 1);
        expect("ACCOUNTING", "ACC-ORPHAN", 1);
        expect("ACCOUNTING", "ACC-BALANCE", 1); // the wrong credit amount unbalances the ledger

        // ---- Processor reconciliation defects
        Set<Document> procMissing = p.set(nonCardSettleable, 2);
        Set<Document> procAmt = p.set(nonCardSettleable, 1);
        expect("RECONCILIATION", "RC-KEY-INCOMPLETE", 2);
        expect("RECONCILIATION", "RC-DUPLICATE_LEFT", 3);
        expect("RECONCILIATION", "RC-MISSING_IN_RIGHT", 2);
        expect("RECONCILIATION", "RC-MISSING_IN_LEFT", 1);
        expect("RECONCILIATION", "RC-AMOUNT_MISMATCH", 1);

        // ---- Settlement reconciliation defects
        Set<Document> setMissing = p.set(nonCardSettleable, 2);
        Set<Document> setAmt = p.set(nonCardSettleable, 1);
        expect("SETTLEMENT", "RC-KEY-INCOMPLETE", 2);
        expect("SETTLEMENT", "RC-DUPLICATE_LEFT", 3);
        expect("SETTLEMENT", "RC-MISSING_IN_RIGHT", 2);
        expect("SETTLEMENT", "RC-AMOUNT_MISMATCH", 1);

        // ---- Auth ↔ clearing defects
        Set<Document> mcNoClr = p.set(mcCard, 1);
        Set<Document> mcAmt = p.set(mcCard, 1);
        Set<Document> mcPartial = p.set(mcCard, 1);
        Set<Document> mcDupClr = p.set(mcCard, 1);
        Set<Document> visaNoClr = p.set(visaCard, 1);
        expect("AUTH_CLEARING", "RC-MISSING_IN_RIGHT", 2);
        expect("AUTH_CLEARING", "RC-MISSING_IN_LEFT", 1);
        expect("AUTH_CLEARING", "RC-AMOUNT_MISMATCH", 1);
        expect("AUTH_CLEARING", "RC-DUPLICATE_RIGHT", 1);

        // ---- Derived collections (from originals only)
        List<Document> processor = new ArrayList<>();
        List<Document> entries = new ArrayList<>();
        List<Document> settlements = new ArrayList<>();
        List<Document> mcAuth = new ArrayList<>(), mcClr = new ArrayList<>(), visaAuth = new ArrayList<>(), visaClr = new ArrayList<>();
        Date posting = at(businessDate, 23, 0);
        Date tPlus1 = at(businessDate.plusDays(1), 4, 0);
        for (Document d : txns) {
            String id = d.getString("txnId");
            boolean ok = success.test(d);
            BigDecimal gross = grossOf(d);
            if (id != null && ok) {
                BigDecimal procAmount = procAmt.contains(d) ? gross.add(new BigDecimal("10.00")) : gross;
                if (!procMissing.contains(d)) {
                    processor.add(new Document("procTxnId", id).append("amount", dec(procAmount)).append("currency", d.getString("currency"))
                            .append("processor", d.getString("processor")).append("procDate", d.getDate("txnDate")));
                }
                if (!accMissing.contains(d)) {
                    String tt = ttFor(d);
                    String dr = drFor(tt), cr = crFor(tt);
                    if (accWrongTt.contains(d)) tt = "SYN-TT02";
                    if (accWrongDr.contains(d)) dr = "SYN Suspense Ledger";
                    BigDecimal crAmt = accWrongCrAmt.contains(d) ? gross.add(new BigDecimal("5.00")) : gross;
                    String status = accBadStatus.contains(d) ? "REJECTED" : "POSTED";
                    entries.add(entry(id, tt, dr, cr, gross, crAmt, status, posting));
                    if (accDup.contains(d)) entries.add(entry(id, tt, dr, cr, gross, crAmt, status, posting));
                }
                if (nonCardSettleable.test(d) && !setMissing.contains(d)) {
                    BigDecimal net = bd(amounts(d), "net");
                    settlements.add(new Document("txnRef", id).append("settleAmount", dec(setAmt.contains(d) ? net.subtract(new BigDecimal("2.50")) : net))
                            .append("currency", d.getString("currency")).append("settleDate", tPlus1).append("status", "PAID"));
                }
                if (card.test(d) && d.getString("rrn") != null) {
                    boolean mc = "MASTERCARD".equals(d.getString("paymentMethod"));
                    Document auth = schemeRec(d, gross, "AUTH", d.getDate("txnDate"));
                    (mc ? mcAuth : visaAuth).add(auth);
                    if (!mcNoClr.contains(d) && !visaNoClr.contains(d)) {
                        BigDecimal clrAmt = mcAmt.contains(d) ? gross.add(new BigDecimal("1.00"))
                                : mcPartial.contains(d) ? gross.subtract(new BigDecimal("1.00")) : gross;
                        (mc ? mcClr : visaClr).add(schemeRec(d, clrAmt, "PRESENTMENT", tPlus1));
                        if (mcDupClr.contains(d)) mcClr.add(schemeRec(d, clrAmt, "PRESENTMENT", tPlus1));
                    }
                }
            }
            if (accIneligible.contains(d)) {
                entries.add(entry(id, ttFor(d), drFor(ttFor(d)), crFor(ttFor(d)), gross, gross, "POSTED", posting));
            }
        }
        // Synthetic extra records
        processor.add(new Document("procTxnId", "SYN-PROC-ONLY-0001").append("amount", dec(new BigDecimal("150.00")))
                .append("currency", "INR").append("processor", "PayU").append("procDate", at(businessDate, 12, 0)));
        entries.add(entry("SYN-ORPHAN-0001", "SYN-TT01", drFor("SYN-TT01"), crFor("SYN-TT01"), new BigDecimal("99.00"),
                new BigDecimal("99.00"), "POSTED", posting));
        mcAuth.add(new Document("txnRef", "SYN-REV-0001").append("rrn", "990000000001").append("authCode", "SYN001")
                .append("amount", dec(new BigDecimal("500.00"))).append("currency", "INR").append("mti", "SYN-AUTH")
                .append("type", "REVERSAL").append("procDate", at(businessDate, 10, 0)));
        mcClr.add(new Document("txnRef", "SYN-CLR-ONLY-0001").append("rrn", "990000000002").append("amount", dec(new BigDecimal("75.00")))
                .append("currency", "INR").append("mti", "SYN-CLR").append("type", "PRESENTMENT").append("procDate", tPlus1));

        // Duplicates of originals (inserted last so originals keep lower _id)
        for (Document src : dupSources) {
            Document copy = new Document(src);
            copy.put("_id", new ObjectId());
            txns.add(copy);
        }

        db.getCollection("syn_cs_transactions").insertMany(txns);
        db.getCollection("syn_processor_transactions").insertMany(processor);
        db.getCollection("syn_accounting_entries").insertMany(entries);
        db.getCollection("syn_merchant_settlements").insertMany(settlements);
        db.getCollection("syn_mc_authorizations").insertMany(mcAuth);
        db.getCollection("syn_mc_clearing").insertMany(mcClr);
        db.getCollection("syn_visa_authorizations").insertMany(visaAuth);
        db.getCollection("syn_visa_clearing").insertMany(visaClr);
        seedReports(db);
        seedFiles(db);
        seedSchemeFiles(db, mcAuth);
        seedUtilities(db);
        seedLedgerBalances(db, entries);
        for (String c : List.of("syn_cs_transactions", "syn_processor_transactions", "syn_merchant_settlements", "syn_mc_authorizations",
                "syn_mc_clearing", "syn_visa_authorizations", "syn_visa_clearing")) {
            db.getCollection(c).createIndex(new Document(c.equals("syn_cs_transactions") ? "txnDate"
                    : c.equals("syn_merchant_settlements") ? "settleDate" : "procDate", 1));
        }
        db.getCollection("syn_accounting_entries").createIndex(new Document("postingDate", 1));
        log.info("Seeded SYNTHETIC demo data for business date {} into database {}", businessDate, DB);
    }

    private void seedReports(MongoDatabase db) {
        Date gen = at(businessDate.plusDays(1), 0, 0);
        List<Document> r = new ArrayList<>();
        String ymd = businessDate.toString().replace("-", "");
        r.add(report("SYN_SETTLEMENT_PAYU_" + ymd + ".csv", "SETTLEMENT", "PayU", gen, 9, 45, "PROCESSED"));   // delayed (cut-off 09:00)
        r.add(report("SYN_SETTLEMENT_SMARTPAY_" + ymd + ".csv", "SETTLEMENT", "SmartPay", gen, 6, 10, "PROCESSED"));
        r.add(report("SYN_SETTLEMENT_SMARTPAY_" + ymd + "_R1.csv", "SETTLEMENT", "SmartPay", gen, 6, 40, "PROCESSED")); // duplicate
        r.add(report("SYN_SETTLEMENT_AIRTEL_" + ymd + ".csv", "SETTLEMENT", "Airtel", gen, 6, 20, "PROCESSED"));
        r.add(report("SYN_CHARGEBACK_" + ymd + ".csv", "CHARGEBACK", null, gen, 7, 0, "PROCESSED"));
        r.add(report("SYN_GST_" + ymd + ".csv", "GST", null, gen, 7, 30, "FAILED"));                           // failed
        r.add(report("SYN_ADHOC_EXTRACT_" + ymd + ".csv", "ADHOC", null, gen, 8, 0, "PROCESSED"));            // unexpected
        String gd = businessDate.plusDays(1).format(java.time.format.DateTimeFormatter.ofPattern("ddMMyyyy"));
        r.add(report("SYN_MC_OUTGOING_SUMMARY_" + gd + "_1512.csv", "SCHEME_SUMMARY", null, gen, 15, 12, "PROCESSED"));
        r.add(report("SYN_MC_OUTGOING_SUMMARY_" + gd + "_1613.csv", "SCHEME_SUMMARY", null, gen, 16, 13, "PROCESSED")); // regenerated – allowed
        r.add(report("SYN_VISA_OUTGOING_SUMMARY_" + gd + "_1612.csv", "SCHEME_SUMMARY", null, gen, 16, 20, "PROCESSED")); // name time 16:12 vs 16:20
        // SYN_MIS_DAILY is intentionally missing
        db.getCollection("syn_cs_reports").insertMany(r);
        expect("REPORTS", "INV-MISSING", 1);
        expect("REPORTS", "INV-DUPLICATE", 1);
        expect("REPORTS", "INV-DELAYED", 1);
        expect("REPORTS", "INV-STATUS", 1);
        expect("REPORTS", "INV-UNEXPECTED", 1);
        expect("REPORTS", "INV-NAME-TIMESTAMP", 1);
    }

    private void seedFiles(MongoDatabase db) {
        Date day = at(businessDate.plusDays(1), 0, 0);
        String ymd = businessDate.toString().replace("-", "");
        db.getCollection("syn_incoming_files").insertMany(List.of(
                file("SYN_MC_IN_" + ymd + "_101.dat", "MC_IN", 101, day, 2, 0, 1200, 1199, 0),   // trailer mismatch
                file("SYN_VISA_IN_" + ymd + "_205.dat", "VISA_IN", 205, day, 2, 30, 900, 900, 3), // rejected records
                file("SYN_UPI_IN_" + ymd + "_302.dat", "UPI_IN", 302, day, 3, 0, 4000, 4000, 0),
                file("SYN_UPI_MSR_" + ymd + ".csv", "UPI_MSR", 1, day, 4, 0, 0, 0, 0)
                        .append("status", "FAILED").append("records", 812L).append("trailerRecords", 812L)
                        .append("errorMessage", "SYN: header record date does not match business date")));
        expect("INCOMING_FILES", "INV-COUNT", 1);
        expect("INCOMING_FILES", "INV-STATUS", 1);
        expect("INCOMING_FILES", "INV-REJECTED", 1);
        db.getCollection("syn_outgoing_files").insertMany(List.of(
                file("SYN_MC_OUT_" + ymd + "_11.dat", "MC_OUT", 11, day, 1, 0, 300, 300, 0),
                file("SYN_SETTLEMENT_OUT_" + ymd + "_7.dat", "SETTLEMENT_OUT", 7, day, 5, 0, 250, 250, 0)));
        // SYN_VISA_OUT intentionally missing
        expect("OUTGOING_FILES", "INV-MISSING", 1);
    }

    // -------------------------------------------------------------------------------------------------------------

    private Document baseTxn(int i, List<String> mids) {
        String category = CATEGORIES[rnd.nextInt(CATEGORIES.length)];
        boolean card = category.equals("Cards") || category.equals("Cross Border");
        String method = switch (category) {
            case "Cards", "Cross Border" -> rnd.nextBoolean() ? "VISA" : "MASTERCARD";
            case "EMI" -> {
                rnd.nextBoolean();   // keeps the random sequence (and the injected-defect manifest) unchanged
                yield "RUPAY";
            }
            case "UPI" -> "UPI";
            case "Netbanking" -> "NETBANKING";
            case "BNPL" -> "BNPL";
            case "Wallets" -> "WALLET";
            default -> "OTHER";
        };
        int roll = rnd.nextInt(100);
        String txnStatus = category.equals("Hold") ? "SUCCESS" : roll < 85 ? "SUCCESS" : roll < 93 ? "FAILED" : "PENDING";
        String type = category.equals("Hold") ? "HOLD" : category.equals("Fee & Others") ? "FEE" : rnd.nextInt(100) < 6 ? "REFUND" : "COMPLETION";
        BigDecimal gross = BigDecimal.valueOf(100 + rnd.nextInt(500_000), 2);
        BigDecimal mdr = gross.multiply(new BigDecimal("0.018")).setScale(2, RoundingMode.HALF_UP);
        BigDecimal gst = mdr.multiply(new BigDecimal("0.18")).setScale(2, RoundingMode.HALF_UP);
        String mid = mids.get(rnd.nextInt(mids.size()));
        boolean ok = txnStatus.equals("SUCCESS");
        String settlement = ok && !category.equals("Hold") ? "SETTLED" : "UNSETTLED";
        String release = category.equals("Hold") ? "HELD" : ok ? "RELEASED" : "NOT_RELEASED";
        String rrn = card || category.equals("UPI") ? String.format("%012d", 100_000_000_000L + i) : null;
        return new Document("_id", new ObjectId())
                .append("txnId", String.format("SYNTXN%08d", i))
                .append("txnDate", at(businessDate, rnd.nextInt(24), rnd.nextInt(60)))
                .append("category", category)
                .append("merchant", new Document("mid", mid).append("name", "SYN Merchant " + mid.substring(4)))
                .append("amounts", new Document("gross", dec(gross)).append("mdr", dec(mdr)).append("gst", dec(gst))
                        .append("net", dec(gross.subtract(mdr).subtract(gst))))
                .append("currency", category.equals("Cross Border") ? "USD" : "INR")
                .append("rrn", rrn)
                .append("arn", card && ok ? String.format("7%022d", i) : null)
                .append("invoiceNo", "SYNINV" + i)
                .append("status", new Document("txn", txnStatus).append("scheme", card ? (ok ? "ACCEPTED" : "DECLINED") : "NA")
                        .append("settlement", settlement).append("release", release))
                .append("txnType", type)
                .append("processor", PROCESSORS[rnd.nextInt(PROCESSORS.length)])
                .append("paymentMethod", method)
                .append("card", card ? new Document("pan", "411111" + String.format("%06d", i) + "1111") : null);
    }

    private static Document schemeRec(Document d, BigDecimal amount, String type, Date date) {
        return new Document("txnRef", d.getString("txnId")).append("rrn", d.getString("rrn"))
                .append("authCode", "SYN" + d.getString("rrn").substring(9)).append("amount", dec(amount))
                .append("currency", d.getString("currency")).append("mti", type.equals("AUTH") ? "SYN-AUTH" : "SYN-CLR")
                .append("type", type).append("procDate", date);
    }

    private static Document entry(String txnRef, String tt, String dr, String cr, BigDecimal drAmt, BigDecimal crAmt,
                                  String status, Date posting) {
        return new Document("txnRef", txnRef).append("ttCode", tt).append("drLedger", dr).append("crLedger", cr)
                .append("drAmount", dec(drAmt)).append("crAmount", dec(crAmt)).append("status", status)
                .append("postingDate", posting).append("ref", "SYNACC-" + UUIDish.next()).append("desc", descFor(tt));
    }

    static String descFor(String tt) {
        return switch (tt) {
            case "SYN-TT02" -> "Refund";
            case "SYN-TT03" -> "Fee";
            case "SYN-TT04" -> "Hold";
            default -> "Approved Transaction";
        };
    }

    /** Scheme outgoing files (.ipm + .blk pairs, Visa .txt), their stored records and control totals. */
    private void seedSchemeFiles(MongoDatabase db, List<Document> mcAuth) {
        LocalDate gd = businessDate.plusDays(1);
        Date day = at(gd, 0, 0);
        java.util.function.BiFunction<Integer, Integer, String> ts = (h, m) ->
                gd.format(java.time.format.DateTimeFormatter.ofPattern("yyDDD")) + String.format("%02d_%02d", h, m);
        String mc01 = "SYN_" + ts.apply(9, 33) + "CARDINTMASTER_01";
        String mc02 = "SYN_" + ts.apply(15, 12) + "CARDINTMASTER_02";
        String mc04 = "SYN_" + ts.apply(16, 13) + "CARDINTMASTER_04";

        // records written into the MC .ipm files: one per authorised (non-reversal) MC transaction
        List<Document> recs = new ArrayList<>();
        for (Document a : mcAuth) {
            if (!"AUTH".equals(a.getString("type"))) continue;
            recs.add(new Document("rrn", a.getString("rrn")).append("txnRef", a.getString("txnRef"))
                    .append("amount", a.get("amount")).append("currency", a.getString("currency")).append("day", day));
        }
        recs.remove(recs.size() - 1);                                                          // not written -> MISSING_IN_RIGHT
        Document bumped = recs.get(0);
        bumped.put("amount", dec(((Decimal128) bumped.get("amount")).bigDecimalValue().add(new BigDecimal("1.00")))); // AMOUNT_MISMATCH
        for (int i = 0; i < recs.size(); i++) recs.get(i).append("file", i >= recs.size() - 2 ? mc04 + ".ipm" : mc01 + ".ipm");
        BigDecimal sum01 = BigDecimal.ZERO, sum04 = BigDecimal.ZERO;
        long n01 = 0, n04 = 0;
        for (Document r : recs) {
            BigDecimal a = ((Decimal128) r.get("amount")).bigDecimalValue();
            if (r.getString("file").startsWith(mc01)) { sum01 = sum01.add(a); n01++; } else { sum04 = sum04.add(a); n04++; }
        }
        recs.add(new Document("rrn", "990000000777").append("txnRef", "SYN-OUT-ONLY-0001").append("amount", dec(new BigDecimal("42.00")))
                .append("currency", "INR").append("day", day).append("file", "SYN_UNKNOWN_FILE.ipm")); // MISSING_IN_LEFT + unknown file
        db.getCollection("syn_outgoing_file_records").insertMany(recs);
        expect("OUTGOING_FILE_DATA", "RC-MISSING_IN_RIGHT", 1);
        expect("OUTGOING_FILE_DATA", "RC-AMOUNT_MISMATCH", 1);
        expect("OUTGOING_FILE_DATA", "RC-MISSING_IN_LEFT", 1);
        expect("OUTGOING_FILE_DATA", "OFD-UNKNOWN-FILE", 1);

        List<Document> files = new ArrayList<>();
        files.add(schemeFile(mc01 + ".ipm", "OUTGOING_MC", day, 9, 33, n01, dec(sum01)));
        files.add(schemeFile(mc01 + ".blk", "OUTGOING_MC", day, 9, 33, null, null));
        files.add(schemeFile("SYN_" + ts.apply(9, 31) + "CARDINTVISA_001.txt", "OUTGOING_VISA", day, 9, 31, null, null));
        files.add(schemeFile(mc02 + ".ipm", "OUTGOING_MC", day, 15, 12, 5L, dec(BigDecimal.ZERO)));        // .blk missing; 5 declared, 0 written
        files.add(schemeFile("SYN_" + ts.apply(15, 12) + "CARDINTVISA_002.txt", "OUTGOING_MC", day, 15, 12, null, null)); // wrong flag
        files.add(schemeFile(mc04 + ".ipm", "OUTGOING_MC", day, 16, 13, n04, dec(sum04.add(new BigDecimal("100.00"))))); // control amount off; seq 03 skipped
        files.add(schemeFile(mc04 + ".blk", "OUTGOING_MC", day, 16, 13, null, null));
        db.getCollection("syn_outgoing_files").insertMany(files);
        expect("OUTGOING_FILES", "INV-COMPANION", 1);
        expect("OUTGOING_FILES", "INV-FLAG-NAME", 1);
        expect("OUTGOING_FILES", "INV-SEQUENCE", 2);   // .ipm 02 -> 04 and .blk 01 -> 04
        expect("OUTGOING_FILE_DATA", "OFD-RECORD-COUNT", 1);
        expect("OUTGOING_FILE_DATA", "OFD-AMOUNT-TOTAL", 1);
    }

    private static Document schemeFile(String name, String flag, Date day, int hh, int mm, Long records, Decimal128 control) {
        return new Document("fileName", name).append("fileType", "SCHEME_OUT").append("day", day)
                .append("receivedAt", new Date(day.getTime() + (hh * 60L + mm) * 60_000))
                .append("status", "OUTGOINGFILE_GENERATED_SUCCESSFULLY").append("flag", flag).append("records", records)
                .append("rejected", 0L).append("downloadStatus", "DOWNLOADED").append("controlAmount", control);
    }

    /** Journal voucher and UPI summary BDF records (C&S Utilities screens). */
    private void seedUtilities(MongoDatabase db) {
        LocalDate gd = businessDate.plusDays(1);
        Date day = at(gd, 12, 0);
        String ymd = businessDate.toString().replace("-", "");
        String jv1 = "SYN_JV_MC_INTL_" + gd.format(java.time.format.DateTimeFormatter.ofPattern("ddMMyy")) + ".csv";
        db.getCollection("syn_journal_vouchers").insertMany(List.of(
                jv(jv1, "SYN_MC_IN_" + ymd + "_101.dat", "MC", "Completed", "INTERNATIONAL", day),
                jv("JV NOT YET TRIGGERED", "SYN_MC_IN_" + ymd + "_102.dat", "MC", "Not Completed", "INTERNATIONAL", day),
                jv("SYN_JV_MC_INTL_A.csv", "SYN_MC_CB_1.txt", "MC", "Completed", "DOMESTIC", day),     // flag vs name
                jv("SYN_JV_VC_INTL_B.csv", "SYN_MC_CB_2.txt", "MC", "Completed", "INTERNATIONAL", day), // scheme vs name
                jv(jv1, "SYN_MC_CB_3.txt", "MC", "Completed", "INTERNATIONAL", day),                    // JV name reused
                jv("SYN_JV_MC_DOM_C.csv", "SYN_MC_CB_4.txt", "MC", "Completed", "DOMESTIC", day)));
        // the Visa incoming file has no JV
        expect("JOURNAL_VOUCHER", "JV-TRIGGERED", 1);
        expect("JOURNAL_VOUCHER", "JV-STATUS", 1);
        expect("JOURNAL_VOUCHER", "JV-FLAG", 1);
        expect("JOURNAL_VOUCHER", "JV-SCHEME", 1);
        expect("JOURNAL_VOUCHER", "JV-DUPLICATE-NAME", 1);
        expect("JOURNAL_VOUCHER", "JV-MISSING", 1);

        java.time.format.DateTimeFormatter longFmt = java.time.format.DateTimeFormatter.ofPattern("d-MMMM-yyyy", java.util.Locale.ENGLISH);
        java.time.format.DateTimeFormatter shortFmt = java.time.format.DateTimeFormatter.ofPattern("d-MMM-yyyy", java.util.Locale.ENGLISH);
        String fd = gd.toString();
        String good = "SYN_UPI_PAYOUT_" + gd.format(longFmt) + "_10.27_1.csv";
        db.getCollection("syn_upi_bdf").insertMany(List.of(
                bdf(good, "SYN_UPI_MSR_" + ymd + ".csv", fd, true, at(gd, 11, 57)),
                bdf("SYN_UPI_PAYOUT_" + gd.minusDays(30).format(shortFmt) + "_11.06_MANDATE.csv", "SYN_UPI_OTHER_1.csv", fd, true, at(gd, 12, 0)),
                bdf("SYN_UPI_PAYOUT_" + gd.format(longFmt) + "_10.30_2.csv", "SYN_UPI_OTHER_2.csv", fd, false, null),
                bdf("SYN_UPI_PAYOUT_" + gd.format(longFmt) + "_10.31_3.csv", "SYN_UPI_OTHER_3.csv", fd, true, at(gd.minusDays(1), 18, 0)),
                bdf(good, "SYN_UPI_MSR_" + ymd + ".csv", fd, true, at(gd, 12, 5))));
        expect("UPI_BDF", "BDF-FILE-DATE", 1);
        expect("UPI_BDF", "BDF-GENERATED", 1);
        expect("UPI_BDF", "BDF-PROCESSED-ORDER", 1);
        expect("UPI_BDF", "BDF-DUPLICATE", 1);
    }

    private static Document jv(String name, String file, String scheme, String status, String flag, Date day) {
        return new Document("jvName", name).append("file", file).append("scheme", scheme).append("status", status)
                .append("flag", flag).append("jvDate", day);
    }

    private static Document bdf(String name, String link, String fileDate, boolean generated, Date processed) {
        return new Document("fileName", name).append("msrFile", link).append("fileDate", fileDate)
                .append("bdfGenerated", generated).append("processedAt", processed);
    }

    /** Daily per-ledger balances consistent with the entries, except one roll-forward and one carry-forward defect. */
    private void seedLedgerBalances(MongoDatabase db, List<Document> entries) {
        Map<String, BigDecimal> movement = new java.util.TreeMap<>();
        for (Document e : entries) {
            movement.merge(e.getString("drLedger"), ((Decimal128) e.get("drAmount")).bigDecimalValue(), BigDecimal::add);
            movement.merge(e.getString("crLedger"), ((Decimal128) e.get("crAmount")).bigDecimalValue().negate(), BigDecimal::add);
        }
        List<Document> balances = new ArrayList<>();
        int i = 0;
        for (Map.Entry<String, BigDecimal> m : movement.entrySet()) {
            BigDecimal opening = new BigDecimal("1000000.00").add(BigDecimal.valueOf(1000L * i)).multiply(BigDecimal.valueOf(i % 2 == 0 ? 1 : -1));
            BigDecimal closing = opening.add(m.getValue());
            if (i == 0) closing = closing.add(new BigDecimal("10.00"));                       // roll-forward defect
            BigDecimal previousClosing = i == 1 ? opening.add(new BigDecimal("25.00")) : opening; // carry-forward defect
            balances.add(balance(m.getKey(), at(businessDate.minusDays(1), 0, 0), previousClosing, previousClosing));
            balances.add(balance(m.getKey(), at(businessDate, 0, 0), opening, closing));
            i++;
        }
        db.getCollection("syn_ledger_balances").insertMany(balances);
        expect("ACCOUNTING", "ACC-LEDGER-ROLLFORWARD", 1);
        expect("ACCOUNTING", "ACC-LEDGER-OPENING", 1);
    }

    private static Document balance(String ledger, Date day, BigDecimal opening, BigDecimal closing) {
        return new Document("ledger", ledger).append("balDate", day)
                .append("opening", dec(opening.abs())).append("openingSide", opening.signum() < 0 ? "CR" : "DR")
                .append("closing", dec(closing.abs())).append("closingSide", closing.signum() < 0 ? "CR" : "DR");
    }

    private static Document report(String name, String type, String processor, Date genDate, int hh, int mm, String status) {
        return new Document("fileName", name).append("reportType", type).append("processor", processor)
                .append("genDate", genDate).append("genTime", new Date(genDate.getTime() + (hh * 60L + mm) * 60_000))
                .append("status", status).append("flag", "A").append("size", 2048L).append("records", 120L);
    }

    private static Document file(String name, String type, int seq, Date day, int hh, int mm, long records, long trailer, long rejected) {
        return new Document("fileName", name).append("fileType", type).append("seq", seq).append("day", day)
                .append("receivedAt", new Date(day.getTime() + (hh * 60L + mm) * 60_000)).append("status", "PROCESSED")
                .append("flag", "A").append("records", records).append("trailerRecords", trailer).append("rejected", rejected)
                .append("downloadStatus", "DOWNLOADED");
    }

    static String ttFor(Document d) {
        return switch (d.getString("txnType")) {
            case "REFUND" -> "SYN-TT02";
            case "FEE" -> "SYN-TT03";
            case "HOLD" -> "SYN-TT04";
            default -> "SYN-TT01";
        };
    }

    static String drFor(String tt) {
        return switch (tt) {
            case "SYN-TT01" -> "SYN Merchant Acquiring";
            default -> "SYN Merchant Payable";
        };
    }

    static String crFor(String tt) {
        return switch (tt) {
            case "SYN-TT01" -> "SYN Merchant Payable";
            case "SYN-TT02" -> "SYN Merchant Acquiring";
            case "SYN-TT03" -> "SYN Fee Income";
            default -> "SYN Merchant Hold Reserve";
        };
    }

    private static Date at(LocalDate d, int h, int m) {
        return Date.from(d.atTime(LocalTime.of(h, m)).toInstant(ZoneOffset.UTC));
    }

    private static Decimal128 dec(BigDecimal b) {
        return new Decimal128(b);
    }

    private static Document amounts(Document d) {
        return d.get("amounts", Document.class);
    }

    private static Document status(Document d) {
        return d.get("status", Document.class);
    }

    private static Document merchant(Document d) {
        return d.get("merchant", Document.class);
    }

    private static String st(Document d, String k) {
        return status(d).getString(k);
    }

    private static BigDecimal bd(Document amounts, String k) {
        Object v = amounts.get(k);
        return v instanceof Decimal128 x ? x.bigDecimalValue() : new BigDecimal(v.toString());
    }

    private static BigDecimal grossOf(Document d) {
        return bd(amounts(d), "gross");
    }

    /** Draws distinct targets so that injected defects never overlap. */
    private static final class Pools {
        private final List<Document> all;
        private final Set<Document> used = Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        private final Random rnd;

        Pools(List<Document> all, Random rnd) {
            this.all = all;
            this.rnd = rnd;
        }

        List<Document> take(Predicate<Document> filter, int n) {
            List<Document> candidates = new ArrayList<>(all.stream().filter(d -> !used.contains(d)).filter(filter).toList());
            Collections.shuffle(candidates, rnd);
            if (candidates.size() < n) throw new IllegalStateException("Not enough synthetic candidates");
            List<Document> out = new ArrayList<>(candidates.subList(0, n));
            used.addAll(out);
            return out;
        }

        Set<Document> set(Predicate<Document> filter, int n) {
            Set<Document> s = Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            s.addAll(take(filter, n));
            return s;
        }
    }

    private static final class UUIDish {
        private static long n = 0;

        static synchronized String next() {
            return String.format("%08d", ++n);
        }
    }
}
