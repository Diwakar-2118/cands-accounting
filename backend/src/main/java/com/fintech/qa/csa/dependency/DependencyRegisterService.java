package com.fintech.qa.csa.dependency;

import com.fintech.qa.csa.config.PlatformConfig;
import com.fintech.qa.csa.config.PlatformConfigLoader;
import com.fintech.qa.csa.modules.scheme.SpecCatalog;
import com.fintech.qa.csa.source.ReadOnlyMongoGateway;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * Live view of what is missing before the platform can confirm completeness. Missing configuration is shown here and
 * never treated as a successful validation.
 */
@Service
public class DependencyRegisterService {

    public enum State { SATISFIED, MISSING, PARTIAL }

    public record Dependency(String id, String name, String blocks, State state, String detail) {
    }

    static final List<String> LOGICAL_CATEGORIES = List.of("CS_TRANSACTIONS", "PROCESSOR_TRANSACTIONS", "MC_AUTHORIZATION",
            "MC_CLEARING", "VISA_AUTHORIZATION", "VISA_CLEARING", "INCOMING_FILES", "OUTGOING_FILES", "SCHEME_REPORTS",
            "RECONCILIATION", "ACCOUNTING_ENTRIES", "MERCHANT_SETTLEMENT");

    private final PlatformConfigLoader loader;
    private final ReadOnlyMongoGateway gateway;

    public DependencyRegisterService(PlatformConfigLoader loader, ReadOnlyMongoGateway gateway) {
        this.loader = loader;
        this.gateway = gateway;
    }

    public List<Dependency> register() {
        PlatformConfig c = loader.get();
        List<Dependency> out = new ArrayList<>();
        ReadOnlyMongoGateway.SourceStatus st = gateway.status();
        out.add(new Dependency("DEP-01", "Read-only MongoDB access", "All modules",
                st.reachable() ? State.SATISFIED : State.MISSING,
                st.reachable() ? "Connected to " + st.database() : String.valueOf(st.problem())));

        long mapped = LOGICAL_CATEGORIES.stream().filter(k -> c.categories.containsKey(k) && c.categories.get(k).isConfigured()).count();
        List<String> missing = LOGICAL_CATEGORIES.stream().filter(k -> !c.categories.containsKey(k) || !c.categories.get(k).isConfigured()).toList();
        out.add(new Dependency("DEP-02", "Collection ↔ logical category mapping", "All modules",
                mapped == LOGICAL_CATEGORIES.size() ? State.SATISFIED : mapped == 0 ? State.MISSING : State.PARTIAL,
                mapped + "/" + LOGICAL_CATEGORIES.size() + " mapped" + (missing.isEmpty() ? "" : "; missing: " + String.join(", ", missing))));

        SpecCatalog cat = SpecCatalog.load(c.scheme.specsDirectory);
        out.add(spec("DEP-03", "Mastercard Authorization & Clearing specification", cat, "MASTERCARD"));
        out.add(spec("DEP-04", "Visa Authorization & Clearing specification", cat, "VISA"));

        out.add(new Dependency("DEP-05", "Approved TT code master & ledger mapping", "Accounting",
                c.ttCodeMaster.isEmpty() ? State.MISSING : State.SATISFIED, c.ttCodeMaster.size() + " TT code rules"
                + (c.accounting.eligibleTransactionStatuses.isEmpty() ? "; eligibility statuses missing" : "")));
        out.add(inventory("DEP-06", "Expected report inventory", c.reportInventory));
        out.add(new Dependency("DEP-07", "Expected incoming / outgoing file inventory", "Incoming / Outgoing files",
                c.incomingFileInventory.isConfigured() && c.outgoingFileInventory.isConfigured() ? State.SATISFIED
                        : c.incomingFileInventory.isConfigured() || c.outgoingFileInventory.isConfigured() ? State.PARTIAL : State.MISSING,
                "incoming: " + c.incomingFileInventory.expected.size() + " items, outgoing: " + c.outgoingFileInventory.expected.size() + " items"));
        long recon = c.reconciliationPairs.stream().filter(p -> "RECONCILIATION".equals(p.module)).count();
        long auth = c.reconciliationPairs.stream().filter(p -> "AUTH_CLEARING".equals(p.module)).count();
        out.add(new Dependency("DEP-08", "Reconciliation matching keys & business-date rules", "Reconciliation, Auth↔Clearing",
                recon > 0 && auth > 0 ? State.SATISFIED : recon + auth > 0 ? State.PARTIAL : State.MISSING,
                recon + " reconciliation pair(s), " + auth + " auth↔clearing pair(s)"));
        out.add(new Dependency("DEP-09", "Settlement cycle, MDR, fee, tax, hold, reserve rules", "Merchant settlement",
                c.settlement.isEmpty() ? State.MISSING : State.PARTIAL, c.settlement.isEmpty() ? "not supplied" : "partially supplied"));
        var tr = c.transactionRules;
        int statusDicts = (int) List.of("transactionType", "transactionStatus", "schemeStatus", "settlementStatus", "paymentReleaseStatus")
                .stream().filter(f -> tr.validValues.containsKey(f)).count();
        out.add(new Dependency("DEP-10", "Valid status dictionaries", "Transactions (TXN-008..012)",
                statusDicts == 5 ? State.SATISFIED : statusDicts == 0 ? State.MISSING : State.PARTIAL, statusDicts + "/5 dictionaries"));
        out.add(new Dependency("DEP-11", "RRN / ARN format rules", "Transactions (TXN-002, TXN-013)",
                !tr.rrnRules.isEmpty() && !tr.arnRules.isEmpty() ? State.SATISFIED
                        : tr.rrnRules.isEmpty() && tr.arnRules.isEmpty() ? State.MISSING : State.PARTIAL,
                tr.rrnRules.size() + " RRN rule(s), " + tr.arnRules.size() + " ARN rule(s)"));
        out.add(new Dependency("DEP-12", "C&S portal screenshots", "UI parity", State.PARTIAL,
                "Supplied: Reports, Scheme Files, Journal Voucher, UPI Summary BDF, Accounting Entry, General Ledger. "
                        + "Screens show labels only; stored field names and values still come from the mapping file"));
        var jv = c.journalVoucher;
        out.add(new Dependency("DEP-14", "Journal voucher collection mapping, status values, JV naming tokens", "Journal Voucher",
                jv.category == null ? State.MISSING
                        : jv.completedStatuses.isEmpty() || jv.flagNameTokens.isEmpty() || jv.schemeNameTokens.isEmpty()
                        || jv.sourceFileCategory == null ? State.PARTIAL : State.SATISFIED,
                jv.category == null ? "not mapped" : "category " + jv.category + ", " + jv.completedStatuses.size()
                        + " completed status value(s), source files: " + jv.sourceFileCategory));
        var bdf = c.upiSummaryBdf;
        out.add(new Dependency("DEP-15", "UPI summary BDF collection mapping and file-name date format", "UPI Summary BDF",
                bdf.category == null ? State.MISSING
                        : bdf.fileNameDateRegex == null || bdf.sourceFileCategory == null ? State.PARTIAL : State.SATISFIED,
                bdf.category == null ? "not mapped" : "category " + bdf.category + ", source files: " + bdf.sourceFileCategory));
        var ofd = c.outgoingFileData;
        long ofdPairs = c.reconciliationPairs.stream().filter(p -> "OUTGOING_FILE_DATA".equals(p.module)).count();
        out.add(new Dependency("DEP-16", "Outgoing scheme file record store and matching keys", "Outgoing file data",
                ofd.recordCategory == null && ofdPairs == 0 ? State.MISSING
                        : ofd.recordCategory != null && ofdPairs > 0 ? State.SATISFIED : State.PARTIAL,
                ofdPairs + " record-level pair(s); control totals " + (ofd.recordCategory == null ? "not configured" : "on " + ofd.recordCategory)
                        + ". IPM / Base II field layouts still need DEP-03 / DEP-04"));
        out.add(new Dependency("DEP-17", "Daily ledger balances and transaction to ledger mapping", "Accounting Entry statement",
                c.accounting.ledgerBalanceCategory == null ? State.MISSING : c.ttCodeMaster.isEmpty() ? State.PARTIAL : State.SATISFIED,
                c.accounting.ledgerBalanceCategory == null ? "ledger balances not mapped; roll-forward cannot be checked"
                        : "balances from " + c.accounting.ledgerBalanceCategory + "; " + c.ttCodeMaster.size() + " transaction to ledger rule(s)"));
        return out;
    }

    private static Dependency spec(String id, String name, SpecCatalog cat, String scheme) {
        int n = cat.forScheme(scheme).size();
        long unclear = cat.forScheme(scheme).stream().filter(r -> r.status != com.fintech.qa.csa.modules.scheme.SpecRule.Status.CONFIRMED).count();
        return new Dependency(id, name, "Scheme spec validation, Auth↔Clearing",
                n == 0 ? State.MISSING : unclear > 0 ? State.PARTIAL : State.SATISFIED,
                n + " rule(s) loaded" + (unclear > 0 ? ", " + unclear + " need clarification" : ""));
    }

    private static Dependency inventory(String id, String name, PlatformConfig.InventoryConfig inv) {
        return new Dependency(id, name, "Reports", inv.isConfigured() ? State.SATISFIED : State.MISSING,
                inv.isConfigured() ? inv.expected.size() + " expected items" : "completeness cannot be confirmed");
    }
}
