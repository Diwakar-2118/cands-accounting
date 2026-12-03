package com.fintech.qa.csa.configuration;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;
import java.util.Map;

/** Configuration page API (ADMIN only, every change audited). */
@RestController
@RequestMapping("/api/configuration")
public class ConfigurationController {

    private final ConfigurationService service;

    public ConfigurationController(ConfigurationService service) {
        this.service = service;
    }

    @GetMapping("/source")
    public Map<String, Object> source() {
        return service.source();
    }

    @PostMapping("/source/test")
    public Map<String, Object> testSource(@RequestBody ConfigurationService.SourceRequest req) {
        return service.testSource(req);
    }

    @PutMapping("/source")
    public Map<String, Object> applySource(@RequestBody ConfigurationService.SourceRequest req, Principal p) {
        return service.applySource(req, p.getName());
    }

    @GetMapping("/mapping")
    public Map<String, Object> mapping() {
        return service.mapping();
    }

    @PostMapping("/mapping/validate")
    public Map<String, Object> validate(@RequestBody ConfigurationService.MappingRequest req) {
        return service.validate(req.yaml());
    }

    @PutMapping("/mapping")
    public Map<String, Object> save(@RequestBody ConfigurationService.MappingRequest req, Principal p) {
        return service.saveMapping(req, p.getName());
    }

    @GetMapping(value = "/mapping/template", produces = MediaType.TEXT_PLAIN_VALUE)
    public String template() {
        return service.template();
    }

    @ExceptionHandler(IllegalStateException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public Map<String, Object> conflict(IllegalStateException e) {
        return Map.of("message", e.getMessage());
    }
}
