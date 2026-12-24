package com.fintech.qa.csa;

import com.fintech.qa.csa.config.PlatformProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties(PlatformProperties.class)
public class PlatformApplication {

    public static void main(String[] args) {
        // Re-resolve host names often: a name can point at several servers of which one is unreachable from this
        // network, and a retry must be able to land on another one instead of the cached address.
        java.security.Security.setProperty("networkaddress.cache.ttl", "5");
        java.security.Security.setProperty("networkaddress.cache.negative.ttl", "2");
        SpringApplication.run(PlatformApplication.class, args);
    }
}
