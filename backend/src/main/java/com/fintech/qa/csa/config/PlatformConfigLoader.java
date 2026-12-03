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

    public PlatformConfigLoader(PlatformProperties properties) {
        this.properties = properties;
        reload();
    }

    public synchronized PlatformConfig reload() {
        String location = properties.getConfigFile();
        if (location == null || location.isBlank()) {
            current = new PlatformConfig();
            loadError = "platform.config-file (PLATFORM_CONFIG_FILE) is not set";
            loadedAt = Instant.now();
            log.warn("No business configuration file configured; all modules will report NOT_CONFIGURED");
            return current;
        }
        String resolved = location.startsWith("classpath:") ? location : (location.startsWith("file:") ? location : "file:" + location);
        Resource resource = new DefaultResourceLoader().getResource(resolved);
        try (InputStream in = resource.getInputStream()) {
            current = parse(in);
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
