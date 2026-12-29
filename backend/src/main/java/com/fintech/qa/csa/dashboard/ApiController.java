package com.fintech.qa.csa.dashboard;

import com.fintech.qa.csa.audit.AuditService;
import com.fintech.qa.csa.config.PlatformConfigLoader;
import com.fintech.qa.csa.core.Severity;
import com.fintech.qa.csa.dependency.DependencyRegisterService;
import com.fintech.qa.csa.discovery.SchemaDiscoveryService;
import com.fintech.qa.csa.exception.ExceptionRecord;
import com.fintech.qa.csa.exception.ExceptionService;
import com.fintech.qa.csa.execution.Execution;
import com.fintech.qa.csa.execution.ExecutionService;
import com.fintech.qa.csa.execution.ModuleName;
import com.fintech.qa.csa.modules.accounting.AccountingModule;
import com.fintech.qa.csa.modules.recon.ReconModule;
import com.fintech.qa.csa.modules.scheme.SpecCatalog;
import com.fintech.qa.csa.source.ReadOnlyMongoGateway;
import org.bson.Document;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.security.Principal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** REST API. Business data is read-only; writes go to the application database only. */
@RestController
@RequestMapping("/api")
public class ApiController {

    private final ExecutionService executions;
    private final ExceptionService exceptions;
    private final DashboardService dashboard;
    private final DependencyRegisterService dependencies;
    private final SchemaDiscoveryService discovery;
    private final PlatformConfigLoader config;
    private final ReadOnlyMongoGateway gateway;
    private final AuditService audit;
    private final com.fintech.qa.csa.configuration.ConfigurationService configuration;

    public ApiController(ExecutionService executions, ExceptionService exceptions, DashboardService dashboard,
                         DependencyRegisterService dependencies, SchemaDiscoveryService discovery,
                         PlatformConfigLoader config, ReadOnlyMongoGateway gateway, AuditService audit,
                         com.fintech.qa.csa.configuration.ConfigurationService configuration) {
        this.configuration = configuration;
        this.executions = executions;
        this.exceptions = exceptions;
        this.dashboard = dashboard;
        this.dependencies = dependencies;
        this.discovery = discovery;
        this.config = config;
        this.gateway = gateway;
        this.audit = audit;
    }

    // ------------------------------------------------------------------ identity / status

    @GetMapping("/me")
    public Map<String, Object> me(Principal p, org.springframework.security.core.Authentication auth) {
        return Map.of("username", p.getName(),
                "roles", auth.getAuthorities().stream().map(a -> a.getAuthority().replace("ROLE_", "")).toList());
    }

    @GetMapping("/source/status")
    public Map<String, Object> sourceStatus() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", gateway.status());
        Map<String, Object> counts = new LinkedHashMap<>();
        if (gateway.isConfigured()) {
            config.get().categories.forEach((logical, m) -> {
                if (!m.isConfigured()) return;
                try {
                    counts.put(logical, Map.of("collection", m.collection, "estimatedCount", gateway.estimatedCount(m.collection)));
                } catch (RuntimeException e) {
                    counts.put(logical, Map.of("collection", m.collection, "error", e.getMessage()));
                }
            });
        }
        out.put("collections", counts);
        out.put("recentQueryFailures", gateway.recentFailures());
        return out;
    }

    @GetMapping("/dependencies")
    public List<DependencyRegisterService.Dependency> dependencies() {
        return dependencies.register();
    }

    @GetMapping("/discovery")
    public Map<String, Object> discover(@RequestParam(defaultValue = "200") int sampleSize,
                                        @RequestParam(required = false) String database,
                                        @RequestParam(defaultValue = "") List<String> collection, Principal p) {
        audit.record(p.getName(), "DISCOVERY", null, Map.of("sampleSize", sampleSize, "database", database == null ? "" : database));
        return discovery.discover(Math.min(Math.max(sampleSize, 1), 1000), true, database, collection);
    }

    /** Databases on the source server and, for each, the estimated size of the named collections (read-only). */
    @GetMapping("/discovery/databases")
    public Map<String, Object> databases(@RequestParam(defaultValue = "") List<String> collection, Principal p) {
        audit.record(p.getName(), "DISCOVERY", null, Map.of("databases", true, "collections", String.join(",", collection)));
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        for (String db : gateway.listDatabaseNames()) {
            if (List.of("admin", "local", "config").contains(db)) continue;
            Map<String, Object> m = new java.util.LinkedHashMap<>();
            for (String c : collection) {
                try {
                    if (gateway.listCollectionNames(db).contains(c)) m.put(c, gateway.estimatedCount(db, c));
                } catch (RuntimeException e) {
                    m.put(c, "not readable");
                }
            }
            out.put(db, m);
        }
        return out;
    }

    @GetMapping("/config")
    public Map<String, Object> configView() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("config", config.get());
        out.put("loadError", config.getLoadError());
        out.put("loadedAt", config.getLoadedAt());
        out.put("origin", config.getOrigin());
        return out;
    }

    @PostMapping("/config/reload")
    public Map<String, Object> reload(Principal p) {
        configuration.reloadMapping();
        audit.record(p.getName(), "CONFIG_RELOAD", null, Map.of());
        return configView();
    }

    @GetMapping("/specs")
    public Map<String, Object> specs() {
        SpecCatalog c = SpecCatalog.load(config.get().scheme.specsDirectory);
        return Map.of("directory", String.valueOf(config.get().scheme.specsDirectory), "files", c.files(),
                "rules", c.rules(), "issues", c.issues());
    }

    @GetMapping("/audit")
    public List<Document> audit(@RequestParam(defaultValue = "100") int limit) {
        return audit.recent(Math.min(limit, 1000));
    }

    // ------------------------------------------------------------------ executions

    public record ExecutionRequest(LocalDate businessDate, List<ModuleName> modules, String trigger) {
    }

    @PostMapping("/executions")
    public ResponseEntity<Map<String, Object>> start(@RequestBody ExecutionRequest req, Principal p) {
        if (req.businessDate() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "businessDate is required");
        }
        Execution e = executions.start(req.businessDate(), req.modules(), req.trigger() == null ? "MANUAL" : req.trigger(), p.getName());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(DashboardService.summary(e));
    }

    @GetMapping("/executions")
    public List<Map<String, Object>> history(@RequestParam(defaultValue = "50") int limit) {
        return executions.history(Math.min(limit, 500)).stream().map(DashboardService::summary).toList();
    }

    @GetMapping("/executions/{id}")
    public Execution execution(@PathVariable String id) {
        Execution e = executions.get(id);
        if (e == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return e;
    }

    @GetMapping("/executions/{id}/match-results")
    public List<Document> matchResults(@PathVariable String id, @RequestParam(required = false) String code,
                                       @RequestParam(defaultValue = "500") int limit) {
        return executions.detailedResults(ReconModule.MATCH_RESULTS, id, code == null ? null : "code", code, Math.min(limit, 5000));
    }

    @GetMapping("/executions/{id}/accounting-results")
    public List<Document> accountingResults(@PathVariable String id, @RequestParam(required = false) Boolean defect,
                                            @RequestParam(defaultValue = "500") int limit) {
        return executions.detailedResults(AccountingModule.ACCOUNTING_RESULTS, id, defect == null ? null : "defect", defect, Math.min(limit, 5000));
    }

    // ------------------------------------------------------------------ dashboard

    @GetMapping("/dashboard/overview")
    public Map<String, Object> overview(@RequestParam(required = false) String executionId) {
        return dashboard.overview(executionId);
    }

    @GetMapping("/transactions/{ref}/lifecycle")
    public Map<String, Object> lifecycle(@PathVariable String ref, @RequestParam(required = false) String executionId) {
        return dashboard.lifecycle(ref, executionId);
    }

    // ------------------------------------------------------------------ exceptions

    private static ExceptionService.Filter filter(String executionId, ModuleName module, Severity severity,
                                                  ExceptionRecord.Status status, String processor, String paymentMethod,
                                                  String transactionId, String ruleId, LocalDate from, LocalDate to) {
        return new ExceptionService.Filter(blank(executionId), module, severity, status, blank(processor), blank(paymentMethod),
                blank(transactionId), blank(ruleId), from, to);
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    @GetMapping("/exceptions")
    public Map<String, Object> exceptions(@RequestParam(required = false) String executionId,
                                          @RequestParam(required = false) ModuleName module,
                                          @RequestParam(required = false) Severity severity,
                                          @RequestParam(required = false) ExceptionRecord.Status status,
                                          @RequestParam(required = false) String processor,
                                          @RequestParam(required = false) String paymentMethod,
                                          @RequestParam(required = false) String transactionId,
                                          @RequestParam(required = false) String ruleId,
                                          @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                          @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                          @RequestParam(defaultValue = "0") int page,
                                          @RequestParam(defaultValue = "50") int size) {
        return exceptions.page(filter(executionId, module, severity, status, processor, paymentMethod, transactionId, ruleId, from, to),
                Math.max(page, 0), Math.min(Math.max(size, 1), 500));
    }

    @GetMapping("/exceptions/export")
    public ResponseEntity<byte[]> export(@RequestParam(defaultValue = "csv") String format,
                                         @RequestParam(required = false) String executionId,
                                         @RequestParam(required = false) ModuleName module,
                                         @RequestParam(required = false) Severity severity,
                                         @RequestParam(required = false) ExceptionRecord.Status status,
                                         @RequestParam(required = false) String processor,
                                         @RequestParam(required = false) String paymentMethod,
                                         @RequestParam(required = false) String transactionId,
                                         @RequestParam(required = false) String ruleId,
                                         @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                         @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                         Principal p) throws IOException {
        List<ExceptionRecord> rows = exceptions.all(filter(executionId, module, severity, status, processor, paymentMethod,
                transactionId, ruleId, from, to), 200_000);
        audit.record(p.getName(), "EXCEPTION_EXPORT", executionId, Map.of("format", format, "rows", rows.size()));
        boolean xlsx = "xlsx".equalsIgnoreCase(format);
        byte[] body = xlsx ? exceptions.xlsx(rows) : exceptions.csv(rows);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=exceptions." + (xlsx ? "xlsx" : "csv"))
                .contentType(xlsx ? MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
                        : MediaType.parseMediaType("text/csv"))
                .body(body);
    }

    public record StatusUpdate(ExceptionRecord.Status status, String comment) {
    }

    @PatchMapping("/exceptions/{id}")
    public ExceptionRecord updateStatus(@PathVariable String id, @RequestBody StatusUpdate u, Principal p) {
        if (u.status() == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "status is required");
        audit.record(p.getName(), "EXCEPTION_STATUS", id, Map.of("status", u.status().name()));
        ExceptionRecord r = exceptions.updateStatus(id, u.status(), u.comment());
        if (r == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return r;
    }
}
