package com.fintech.qa.csa.candsapi;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** Dashboard: platform and scheme counts read live from the C&S application API of the active environment. */
@RestController
public class CandsApiController {

    private final CandsApiService service;
    private final AccountingLedgerService ledger;
    private final SchemeFilesService schemeFiles;
    private final FieldMatchService fieldMatch;
    private final UpiBdfService upiBdf;
    private final ReportsService reports;
    private final PaymentFilesService paymentFiles;
    private final AcqTransactionService acq;

    public CandsApiController(CandsApiService service, AccountingLedgerService ledger, SchemeFilesService schemeFiles,
                              FieldMatchService fieldMatch, UpiBdfService upiBdf,
                              ReportsService reports, PaymentFilesService paymentFiles, AcqTransactionService acq) {
        this.acq = acq;
        this.reports = reports;
        this.paymentFiles = paymentFiles;
        this.fieldMatch = fieldMatch;
        this.upiBdf = upiBdf;
        this.schemeFiles = schemeFiles;
        this.service = service;
        this.ledger = ledger;
    }

    /** Accounting entries posted in the dates, ledger style, each cross-checked against the C&S transactions (read-only). */
    @GetMapping("/api/accounting/ledger")
    public Map<String, Object> ledger(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                      @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                      @RequestParam(required = false) String q,
                                      @RequestParam(required = false) String description,
                                      @RequestParam(required = false) String side,
                                      @RequestParam(required = false) String line,
                                      @RequestParam(required = false) String collection,
                                      @RequestParam(required = false) String cands,
                                      @RequestParam(required = false) String tt,
                                      @RequestParam(defaultValue = "false") boolean refresh,
                                      @RequestParam(defaultValue = "0") int page,
                                      @RequestParam(defaultValue = "200") int size) {
        return ledger.ledger(from, to, q, description, side, line, collection, cands, tt, refresh, page, Math.min(Math.max(size, 1), 1000));
    }

    /** Accounting Entry view: one ledger, per day and description, with counts, amounts and running balance. */
    @GetMapping("/api/accounting/entries")
    public Map<String, Object> ledgerEntries(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                             @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                             @RequestParam(required = false) String ledger,
                                             @RequestParam(defaultValue = "false") boolean refresh,
                                             @RequestParam(defaultValue = "0") int page,
                                             @RequestParam(defaultValue = "25") int size) {
        return this.ledger.ledgerEntries(from, to, ledger, refresh, page, Math.min(Math.max(size, 1), 1000));
    }

    /** The postings behind one Accounting Entry row, for drill-down to the C&S transactions. */
    @GetMapping("/api/accounting/entries/items")
    public Map<String, Object> ledgerEntryItems(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                                @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                                @RequestParam String ledger,
                                                @RequestParam(defaultValue = "") String date,
                                                @RequestParam String description) {
        return this.ledger.ledgerEntryItems(from, to, ledger, date, description);
    }

    /** C&S scheme files (incoming and outgoing) with the daily outgoing-file check. */
    @GetMapping("/api/cands-api/scheme-files")
    public Map<String, Object> schemeFiles(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                           @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                           @RequestParam(defaultValue = "false") boolean refresh) {
        return schemeFiles.schemeFiles(from, to, refresh);
    }

    /** Which coded fields of a C&S collection hold which C&S API field (names and match rates only, no values). */
    @GetMapping("/api/discovery/field-match")
    public Map<String, Object> fieldMatch(@RequestParam(defaultValue = "toucands") String database,
                                          @RequestParam(defaultValue = "cs001") String collection,
                                          @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                          @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                          @RequestParam(defaultValue = "100") int limit) {
        return fieldMatch.match(database, collection, from, to, Math.min(Math.max(limit, 1), 300));
    }

    /** C&S Utilities → UPI Processing Summary BDF, with checks; from / to filter on the file date (optional). */
    @GetMapping("/api/cands-api/upi-bdf")
    public Map<String, Object> upiBdf(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                      @RequestParam(defaultValue = "false") boolean refresh) {
        return upiBdf.files(from, to, refresh);
    }

    /** C&S reports (Transactions → Reports) with the daily check. */
    @GetMapping("/api/cands-api/reports")
    public Map<String, Object> reports(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                       @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                       @RequestParam(defaultValue = "false") boolean refresh) {
        return reports.reports(from, to, refresh);
    }

    /** C&S payment files (Transactions → Payment Files) checked against the C&S payouts. */
    @GetMapping("/api/cands-api/payment-files")
    public Map<String, Object> paymentFiles(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                            @RequestParam(defaultValue = "false") boolean refresh) {
        return paymentFiles.paymentFiles(from, to, refresh);
    }

    /** Field names (no values) seen in the C&S search responses since start-up. */
    @GetMapping("/api/cands-api/fields")
    public List<String> fields() {
        return service.sourceFields();
    }

    /** One scheme file, report or payment file downloaded from C&S as it is (read-only, not stored). */
    @GetMapping("/api/cands-api/files/download")
    public org.springframework.http.ResponseEntity<byte[]> downloadFile(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestParam String name, @RequestParam String flag) throws Exception {
        try {
            CandsApiService.FileDownload f = service.downloadFile(date, name, flag);
            return org.springframework.http.ResponseEntity.ok()
                    .header("Content-Disposition", org.springframework.http.ContentDisposition.attachment().filename(f.fileName()).build().toString())
                    .header("Cache-Control", "no-store")
                    .contentType(org.springframework.http.MediaType.APPLICATION_OCTET_STREAM)
                    .body(f.body());
        } catch (java.util.NoSuchElementException e) {
            return org.springframework.http.ResponseEntity.status(404).header("Content-Type", "text/plain").body(e.getMessage().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (IllegalArgumentException e) {
            return org.springframework.http.ResponseEntity.badRequest().header("Content-Type", "text/plain").body(e.getMessage().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (Exception e) {
            return org.springframework.http.ResponseEntity.status(502).header("Content-Type", "text/plain")
                    .body(CandsApiService.describeError(e).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
    }

    /** One C&S transaction with its life cycle (records sharing its RRN). */
    @GetMapping("/api/cands-api/transaction")
    public Map<String, Object> transaction(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                           @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                           @RequestParam String id) {
        return service.transaction(from, to, id);
    }

    /** The acquiring (Acq) record of a C&S transaction, found by RRN, compared with the C&S record (read-only). */
    @GetMapping("/api/cands-api/transaction/acq")
    public Map<String, Object> transactionAcq(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                              @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                              @RequestParam String id) {
        return acq.validate(from, to, id);
    }

    /** Merchant payments: transactions of the dates grouped by payment reference (utr). */
    @GetMapping("/api/cands-api/payments")
    public Map<String, Object> payments(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                        @RequestParam(required = false) String direction,
                                        @RequestParam(required = false) String merchant,
                                        @RequestParam(required = false) String amount,
                                        @RequestParam(required = false) String ref,
                                        @RequestParam(required = false) String paymentDate,
                                        @RequestParam(defaultValue = "0") int page,
                                        @RequestParam(defaultValue = "25") int size) {
        return service.payments(from, to, direction, merchant, amount, ref, paymentDate, page, size);
    }

    @GetMapping("/api/cands-api/summary")
    public Map<String, Object> summary(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                       @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                       @RequestParam(defaultValue = "false") boolean refresh) {
        return service.summary(from, to, refresh);
    }

    /** The fetched transactions behind the counts, filtered by platform / scheme / group / status, newest first. */
    @GetMapping("/api/cands-api/transactions")
    public Map<String, Object> transactions(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                            @RequestParam(required = false) String platform,
                                            @RequestParam(required = false) String scheme,
                                            @RequestParam(required = false) String group,
                                            @RequestParam(required = false) String status,
                                            @RequestParam(required = false) String q,
                                            @RequestParam(required = false) String accounting,
                                            @RequestParam(defaultValue = "0") int page,
                                            @RequestParam(defaultValue = "100") int size,
                                            @RequestParam Map<String, String> all) {
        Map<String, String> fields = new java.util.HashMap<>();
        all.forEach((k, v) -> {
            if (CandsApiService.FILTER_FIELDS.contains(k) || CandsApiService.EXACT_FIELDS.contains(k) || "amount".equals(k)) {
                fields.put(k, v);
            }
        });
        return service.transactions(from, to, platform, scheme, group, status, q, accounting, fields, page, size);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, Object> bad(IllegalArgumentException e) {
        return Map.of("error", String.valueOf(e.getMessage()));
    }
}
