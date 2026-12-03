package com.fintech.qa.csa.dashboard;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** Scheme-wise / processor-wise transaction view (read-only, from execution results). */
@RestController
@RequestMapping("/api/transaction-view")
public class TransactionViewController {

    private final TransactionViewService view;

    public TransactionViewController(TransactionViewService view) {
        this.view = view;
    }

    @GetMapping("/overview")
    public Map<String, Object> overview(@RequestParam(required = false) String executionId,
                                        @RequestParam(required = false) String currency) {
        return view.overview(executionId, currency);
    }

    @GetMapping("/transactions")
    public Map<String, Object> transactions(@RequestParam(required = false) String executionId,
                                            @RequestParam(required = false) String scheme,
                                            @RequestParam(required = false) String processor,
                                            @RequestParam(required = false) String status,
                                            @RequestParam(required = false) String accounting,
                                            @RequestParam(required = false) String currency,
                                            @RequestParam(defaultValue = "0") int offset,
                                            @RequestParam(defaultValue = "200") int limit) {
        return view.list(executionId, scheme, processor, status, accounting, currency, Math.max(0, offset), Math.max(1, Math.min(limit, 2000)));
    }
}
