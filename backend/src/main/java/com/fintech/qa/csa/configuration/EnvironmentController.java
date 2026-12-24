package com.fintech.qa.csa.configuration;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;
import java.util.Map;

/**
 * Environments. GET /api/environments (every role) feeds the selector in the top bar; switching is for QA analysts and
 * admins; creating / editing / testing connections is ADMIN only (under /api/configuration).
 */
@RestController
public class EnvironmentController {

    private final EnvironmentService service;
    private final LiveSyncService liveSync;

    public EnvironmentController(EnvironmentService service, LiveSyncService liveSync) {
        this.service = service;
        this.liveSync = liveSync;
    }

    @GetMapping("/api/environments")
    public Map<String, Object> list() {
        Map<String, Object> out = new java.util.LinkedHashMap<>(service.list());
        out.put("liveSync", liveSync.status());
        return out;
    }

    @PostMapping("/api/environments/{code}/activate")
    public Map<String, Object> activate(@PathVariable String code, Principal p) {
        return service.activate(code, p.getName());
    }

    @GetMapping("/api/configuration/environments/{code}")
    public Map<String, Object> detail(@PathVariable String code) {
        return service.detail(code);
    }

    @PutMapping("/api/configuration/environments/{code}")
    public Map<String, Object> save(@PathVariable String code, @RequestBody EnvironmentService.EnvRequest req, Principal p) {
        return service.save(code, req, p.getName());
    }

    @DeleteMapping("/api/configuration/environments/{code}")
    public Map<String, Object> delete(@PathVariable String code, Principal p) {
        service.delete(code, p.getName());
        return Map.of("deleted", code);
    }

    @PostMapping("/api/configuration/environments/{code}/test")
    public Map<String, Object> test(@PathVariable String code, @RequestBody(required = false) EnvironmentService.EnvRequest req) {
        return service.test(code, req);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, Object> badRequest(IllegalArgumentException e) {
        return Map.of("error", String.valueOf(e.getMessage()));
    }

    @ExceptionHandler(IllegalStateException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public Map<String, Object> conflict(IllegalStateException e) {
        return Map.of("error", String.valueOf(e.getMessage()));
    }
}
