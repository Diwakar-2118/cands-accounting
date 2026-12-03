package com.fintech.qa.csa.ai;

import com.fintech.qa.csa.audit.AuditService;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.security.Principal;
import java.util.Map;

@RestController
@RequestMapping("/api/qa-assist")
public class AiController {

    private final QaAssistService service;
    private final AuditService audit;

    public AiController(QaAssistService service, AuditService audit) {
        this.service = service;
        this.audit = audit;
    }

    @GetMapping("/status")
    public Map<String, Object> status() {
        return service.status();
    }

    @GetMapping("/edge-cases")
    public Map<String, Object> edgeCases(@RequestParam(required = false) String executionId) {
        return service.missingEdgeCases(executionId);
    }

    @GetMapping("/bug-report/{exceptionId}")
    public ResponseEntity<?> bugReport(@PathVariable String exceptionId, @RequestParam(defaultValue = "json") String format) {
        Map<String, Object> r = service.bugReport(exceptionId);
        if (r == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        if ("md".equalsIgnoreCase(format)) {
            return ResponseEntity.ok().contentType(MediaType.parseMediaType("text/markdown")).body(r.get("markdown"));
        }
        return ResponseEntity.ok(r);
    }

    @PostMapping("/bug-report/{exceptionId}/ai")
    public Map<String, Object> enrich(@PathVariable String exceptionId, Principal p) {
        audit.record(p.getName(), "AI_BUG_ANALYSIS", exceptionId, Map.of());
        Map<String, Object> r = service.enrichBugReport(exceptionId);
        if (r == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return r;
    }

    public record ScenarioRequest(String requirement, String module) {
    }

    @PostMapping("/scenarios")
    public Map<String, Object> scenarios(@RequestBody ScenarioRequest req, Principal p) {
        audit.record(p.getName(), "TEST_SCENARIOS", req.module(), Map.of("aiRequested", req.requirement() != null && !req.requirement().isBlank()));
        return service.scenarios(req.requirement(), req.module());
    }
}
