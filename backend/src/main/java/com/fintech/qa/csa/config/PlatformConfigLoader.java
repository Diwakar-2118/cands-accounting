package com.fintech.qa.csa.config;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;

/**
 * Loads and (on request) reloads the business configuration. A missing file yields an empty configuration,
 * which the dependency register reports as NOT_CONFIGURED – it is never treated as success.
 */
@Component
public class PlatformConfigLoader {

    private static final Logger log = LoggerFactory.getLogger(PlatformConfigLoader.class);
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, true);

    private final PlatformProperties properties;
    private volatile PlatformConfig current = new PlatformConfig();
    private volatile String loadError;
    private volatile Instant loadedAt;
    private volatile String rawYaml;
    private volatile String origin;

    public PlatformConfigLoader(PlatformProperties properties) {
        this.properties = properties;
        reload();
    }

    public synchronized PlatformConfig reload() {
        String location = properties.getConfigFile();
        if (location == null || location.isBlank()) {
            current = new PlatformConfig();
            rawYaml = null;
            origin = null;
            loadError = "No mapping configuration yet – add it on the Configuration page (or set PLATFORM_CONFIG_FILE)";
            loadedAt = Instant.now();
            log.warn("No business configuration file configured; all modules will report NOT_CONFIGURED");
            return current;
        }
        String resolved = location.startsWith("classpath:") ? location : (location.startsWith("file:") ? location : "file:" + location);
        Resource resource = new DefaultResourceLoader().getResource(resolved);
        try (InputStream in = resource.getInputStream()) {
            String text = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            current = parse(new java.io.ByteArrayInputStream(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            rawYaml = text;
            origin = "file " + location;
            loadError = null;
            log.info("Loaded business configuration from {}", location);
        } catch (IOException e) {
            current = new PlatformConfig();
            loadError = "Cannot load configuration '" + location + "': " + e.getMessage();
            log.error(loadError);
        }
        loadedAt = Instant.now();
        return current;
    }

    /** SnakeYAML (safe constructor, resolves anchors/aliases) then strict binding: unknown keys are rejected. */
    public static PlatformConfig parse(InputStream in) throws IOException {
        Object tree = new Yaml(new SafeConstructor(new LoaderOptions())).load(in);
        if (tree == null) {
            return new PlatformConfig();
        }
        try {
            return MAPPER.convertValue(tree, PlatformConfig.class);
        } catch (IllegalArgumentException e) {
            if (e.getCause() instanceof IOException io) {
                throw io;
            }
            throw new IOException(e.getMessage(), e);
        }
    }

    /** True when the mapping comes from PLATFORM_CONFIG_FILE (then the Configuration page cannot replace it). */
    public boolean fileConfigured() {
        String location = properties.getConfigFile();
        return location != null && !location.isBlank();
    }

    /** Applies a validated YAML mapping (saved on the Configuration page). Throws when it does not parse. */
    public synchronized PlatformConfig apply(String yaml, String origin) throws IOException {
        PlatformConfig parsed = parse(new java.io.ByteArrayInputStream(yaml.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        current = parsed;
        rawYaml = yaml;
        this.origin = origin;
        loadError = null;
        loadedAt = Instant.now();
        log.info("Applied business configuration from {}", origin);
        return parsed;
    }

    public String getRawYaml() {
        return rawYaml;
    }

    public String getOrigin() {
        return origin;
    }

    public PlatformConfig get() {
        return current;
    }

    public String getLoadError() {
        return loadError;
    }

    public Instant getLoadedAt() {
        return loadedAt;
    }
}
