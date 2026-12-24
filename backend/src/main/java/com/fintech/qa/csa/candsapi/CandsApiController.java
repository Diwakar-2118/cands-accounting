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

    public CandsApiController(CandsApiService service, AccountingLedgerService ledger) {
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

    /** Field names (no values) seen in the C&S search responses since start-up. */
    @GetMapping("/api/cands-api/fields")
    public List<String> fields() {
        return service.sourceFields();
    }

    /** One C&S transaction with its life cycle (records sharing its RRN). */
    @GetMapping("/api/cands-api/transaction")
    public Map<String, Object> transaction(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                           @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                           @RequestParam String id) {
        return service.transaction(from, to, id);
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
