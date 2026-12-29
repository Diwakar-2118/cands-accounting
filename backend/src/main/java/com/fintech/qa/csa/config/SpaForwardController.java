package com.fintech.qa.csa.config;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * Serves the single-page app for its browser routes, so opening or refreshing
 * e.g. /accounting-ledger loads the page instead of failing. The page itself
 * shows the sign-in screen until the user signs in; all data stays behind /api.
 */
@Controller
public class SpaForwardController {

    /** Browser routes of the React app; keep in step with the permitAll list in SecurityConfig and App.tsx. */
    @GetMapping({"/login", "/module/**", "/cands-transactions", "/cands-transactions/view", "/payments", "/scheme-files", "/upi-summary-bdf", "/reports", "/payment-files", "/accounting-ledger", "/accounting-entry", "/exceptions",
            "/lifecycle", "/scheme-processor", "/executions", "/setup", "/qa-assist"})
    public String index() {
        return "forward:/index.html";
    }
}
