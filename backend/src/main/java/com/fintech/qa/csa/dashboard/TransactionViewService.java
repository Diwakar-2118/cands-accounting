package com.fintech.qa.csa.dashboard;

import com.fintech.qa.csa.config.PlatformConfig.SchemeGroup;
import com.fintech.qa.csa.config.PlatformConfigLoader;
import com.fintech.qa.csa.execution.Execution;
import com.fintech.qa.csa.execution.ExecutionService;
import com.fintech.qa.csa.execution.ExecutionStatus;
import com.fintech.qa.csa.execution.ModuleName;
import com.fintech.qa.csa.execution.ModuleRun;
import com.fintech.qa.csa.modules.accounting.AccountingModule;
import com.fintech.qa.csa.modules.transaction.TransactionModule;
import com.fintech.qa.csa.modules.transaction.TransactionRuleEngine;
import org.bson.Document;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;

/**
 * Scheme-wise and processor-wise transaction view. Reads only the results an execution stored in the application
 * database (transaction_results joined with accounting_results); never queries or changes the source C&S data.
 */
@Service
public class TransactionViewService {

    /** Accounting availability of one transaction, from the ACCOUNTING module of the same execution. */
    public static final String POSTED = "POSTED";
    public static final String NOT_IN_ACCOUNTING = "NOT_IN_ACCOUNTING";
    public static final String ACCOUNTING_MISMATCH = "ACCOUNTING_MISMATCH";
    public static final String NOT_REQUIRED = "NOT_REQUIRED";
    public static final String NOT_VALIDATED = "NOT_VALIDATED";

    private final ExecutionService executions;
    private final MongoTemplate app;
    private final PlatformConfigLoader config;

    public TransactionViewService(ExecutionService executions, MongoTemplate app, PlatformConfigLoader config) {
        this.executions = executions;
        this.app = app;
        this.config = config;
    }

    public Map<String, Object> overview(String executionId, String currency) {
        Execution e = resolve(executionId);
        Map<String, Object> out = header(e);
        if (e == null) return out;
        Map<String, Document> accounting = accountingIndex(e);
        Group total = new Group("All");
        Map<String, Group> schemes = new LinkedHashMap<>();
        boolean schemeConfigured = config.get().transactionView != null && config.get().transactionView.isConfigured();
        if (schemeConfigured) {
            for (SchemeGroup g : config.get().transactionView.schemeGroups) {
                if (g.isConfigured()) schemes.putIfAbsent(g.label, new Group(g.label));
            }
        }
        Map<String, Group> processors = new TreeMap<>();
        java.util.Set<String> currencies = new java.util.TreeSet<>();
        app.getCollection(TransactionModule.TRANSACTION_RESULTS).distinct("currency", new Document("executionId", e.id), String.class)
                .forEach(c -> { if (c != null) currencies.add(c); });
        out.put("currencies", currencies);
        out.put("currency", currency);
        forEachRow(e.id, currencyFilter(currency), row -> {
            String acc = accountingStatus(row, accounting);
            total.add(row, acc);
            if (schemeConfigured) {
                String s = row.getString("scheme");
                schemes.computeIfAbsent(s == null ? TransactionModule.UNMAPPED_SCHEME : s, Group::new).add(row, acc);
            }
            String p = row.getString("processor");
            processors.computeIfAbsent(p == null ? "(missing)" : p, Group::new).add(row, acc);
        });
        out.put("totals", total.toMap());
        out.put("schemeConfigured", schemeConfigured);
        if (!schemeConfigured) {
            out.put("schemeNote", "Scheme groups are not configured (transactionView.schemeGroups) – NOT_CONFIGURED");
        }
        out.put("schemes", schemes.values().stream().filter(g -> g.count > 0 || schemeConfigured).map(Group::toMap).toList());
        List<String> allowed = config.get().transactionRules == null ? List.of() : config.get().transactionRules.processors;
        out.put("processorListConfigured", allowed != null && !allowed.isEmpty());
        out.put("processors", processors.values().stream().map(g -> {
            Map<String, Object> m = g.toMap();
            // A processor outside the configured list is a data defect (TXN processor rule), shown as such.
            m.put("wrongProcessor", allowed != null && !allowed.isEmpty() && !allowed.contains(g.name));
            return m;
        }).toList());
        return out;
    }

    public Map<String, Object> list(String executionId, String scheme, String processor, String statusClass,
                                    String accountingStatus, String currency, int offset, int limit) {
        Execution e = resolve(executionId);
        Map<String, Object> out = header(e);
        if (e == null) return out;
        Map<String, Document> accounting = accountingIndex(e);
        Document q = currencyFilter(currency);
        if (scheme != null) q.append("scheme", scheme);
        if (processor != null) q.append("processor", processor);
        if (statusClass != null) q.append("statusClass", statusClass);
        List<Document> rows = new ArrayList<>();
        long[] total = {0};
        forEachRow(e.id, q, row -> {
            String acc = accountingStatus(row, accounting);
            if (accountingStatus != null && !accountingStatus.equals(acc)) return;
            if (total[0] >= offset && rows.size() < limit) {
                row.remove("_id");
                row.remove("executionId");
                row.append("accountingStatus", acc);
                rows.add(row);
            }
            total[0]++;
        });
        out.put("total", total[0]);
        out.put("offset", offset);
        out.put("rows", rows);
        return out;
    }

    // ------------------------------------------------------------------------------------------------

    private Execution resolve(String executionId) {
        return executionId == null || executionId.isBlank() ? executions.latestWith(ModuleName.TRANSACTION) : executions.get(executionId);
    }

    private static Map<String, Object> header(Execution e) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (e == null) {
            out.put("available", false);
            out.put("message", "No execution with the C&S Transactions module yet – run a validation first");
            return out;
        }
        ModuleRun txn = e.module(ModuleName.TRANSACTION);
        ModuleRun acc = e.module(ModuleName.ACCOUNTING);
        out.put("available", txn != null);
        out.put("executionId", e.id);
        out.put("businessDate", String.valueOf(e.businessDate));
        out.put("transactionModuleStatus", txn == null ? null : txn.status);
        out.put("accountingModuleStatus", acc == null ? null : acc.status);
        out.put("accountingValidated", accountingValidated(acc));
        if (!accountingValidated(acc)) {
            out.put("accountingNote", acc == null ? "Accounting module was not part of this execution"
                    : "Accounting module is " + acc.status + (acc.blockingIssues.isEmpty() ? "" : ": " + String.join("; ", acc.blockingIssues)));
        }
        return out;
    }

    /** Only a completed accounting run (with or without failures) can say a transaction is or is not in accounting. */
    private static boolean accountingValidated(ModuleRun acc) {
        return acc != null && acc.blockingIssues.isEmpty()
                && (acc.status == ExecutionStatus.SUCCESS || acc.status == ExecutionStatus.COMPLETED_WITH_FAILURES);
    }

    private Map<String, Document> accountingIndex(Execution e) {
        if (!accountingValidated(e.module(ModuleName.ACCOUNTING))) return null;
        Map<String, Document> index = new HashMap<>();
        app.getCollection(AccountingModule.ACCOUNTING_RESULTS).find(new Document("executionId", e.id))
                .projection(new Document("transactionId", 1).append("eligible", 1).append("defect", 1).append("entries", 1))
                .forEach(d -> index.put(d.getString("transactionId"), d));
        return index;
    }

    static String accountingStatus(Document row, Map<String, Document> accounting) {
        if (accounting == null) return NOT_VALIDATED;
        Document a = accounting.get(row.getString("transactionId"));
        if (a == null) return NOT_REQUIRED;              // not eligible for accounting and no entries exist
        Object entries = a.get("entries");
        if (!(entries instanceof Number n)) return NOT_VALIDATED;   // stored by an older version
        if (n.intValue() == 0) return Boolean.TRUE.equals(a.getBoolean("eligible")) ? NOT_IN_ACCOUNTING : NOT_REQUIRED;
        return Boolean.TRUE.equals(a.getBoolean("defect")) ? ACCOUNTING_MISMATCH : POSTED;
    }

    private static Document currencyFilter(String currency) {
        return currency == null || currency.isBlank() ? new Document() : new Document("currency", currency);
    }

    private void forEachRow(String executionId, Document filter, Consumer<Document> c) {
        Document q = new Document(filter).append("executionId", executionId);
        app.getCollection(TransactionModule.TRANSACTION_RESULTS).find(q).sort(new Document("transactionId", 1)).forEach(c::accept);
    }

    /** Counts and amounts of one scheme / processor. Amounts stay per currency and exact (BigDecimal). */
    static final class Group {
        final String name;
        long count, success, failed, pending, unclassified, notInAccounting, accountingMismatch, posted;
        final Map<String, BigDecimal> amount = new TreeMap<>();
        final Map<String, BigDecimal> successAmount = new TreeMap<>();

        Group(String name) {
            this.name = name;
        }

        void add(Document row, String acc) {
            count++;
            String cls = row.getString("statusClass");
            String ccy = row.getString("currency") == null ? "(missing)" : row.getString("currency");
            BigDecimal a = row.getString("amount") == null ? null : new BigDecimal(row.getString("amount"));
            if (a != null) amount.merge(ccy, a, BigDecimal::add);
            if (TransactionRuleEngine.STATUS_SUCCESS.equals(cls)) {
                success++;
                if (a != null) successAmount.merge(ccy, a, BigDecimal::add);
            } else if (TransactionRuleEngine.STATUS_FAILED.equals(cls)) failed++;
            else if (TransactionRuleEngine.STATUS_PENDING.equals(cls)) pending++;
            else unclassified++;
            switch (acc) {
                case NOT_IN_ACCOUNTING -> notInAccounting++;
                case ACCOUNTING_MISMATCH -> accountingMismatch++;
                case POSTED -> posted++;
                default -> { }
            }
        }

        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", name);
            m.put("count", count);
            m.put("success", success);
            m.put("failed", failed);
            m.put("pending", pending);
            m.put("unclassified", unclassified);
            m.put("posted", posted);
            m.put("notInAccounting", notInAccounting);
            m.put("accountingMismatch", accountingMismatch);
            m.put("amountByCurrency", fmt(amount));
            m.put("successAmountByCurrency", fmt(successAmount));
            return m;
        }

        private static Map<String, String> fmt(Map<String, BigDecimal> m) {
            Map<String, String> out = new TreeMap<>();
            m.forEach((k, v) -> out.put(k, (v.scale() < 2 ? v.setScale(2) : v).toPlainString()));
            return out;
        }
    }
}
