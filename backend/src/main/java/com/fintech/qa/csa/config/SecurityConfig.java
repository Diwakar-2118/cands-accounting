package com.fintech.qa.csa.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Role-based access: VIEWER (read), QA_ANALYST (+ run executions, export, triage exceptions), ADMIN (+ discovery,
 * config reload). Users come from configuration / environment; with none configured nobody can log in (fail closed).
 * Plain-text ({noop}) passwords are refused outside the demo profile.
 */
@Configuration
public class SecurityConfig {

    private static final Logger log = LoggerFactory.getLogger(SecurityConfig.class);

    @Bean
    PasswordEncoder passwordEncoder() {
        return PasswordEncoderFactories.createDelegatingPasswordEncoder();
    }

    @Bean
    UserDetailsService users(PlatformProperties props, Environment env) {
        boolean demo = Arrays.asList(env.getActiveProfiles()).contains("demo");
        List<UserDetails> users = new ArrayList<>();
        for (PlatformProperties.User u : props.getSecurity().getUsers()) {
            if (u.getUsername() == null || u.getUsername().isBlank() || u.getPassword() == null || u.getPassword().isBlank()) {
                continue;
            }
            if (u.getPassword().startsWith("{noop}") && !demo) {
                log.error("User {} has a plain-text password; refused outside the demo profile", u.getUsername());
                continue;
            }
            users.add(User.withUsername(u.getUsername()).password(u.getPassword())
                    .roles(u.getRoles().toArray(new String[0])).build());
        }
        if (users.isEmpty()) {
            log.warn("No platform users configured (PLATFORM_ADMIN_USER / PLATFORM_ADMIN_PASSWORD_HASH); API access is closed");
        }
        return new InMemoryUserDetailsManager(users);
    }

    @Bean
    SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
                .csrf(c -> c.disable()) // stateless HTTP Basic API, no cookies issued
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a -> a
                        .requestMatchers("/actuator/health", "/", "/index.html", "/assets/**", "/brand/**", "/favicon.svg").permitAll()
                        // browser routes of the React app: they only return index.html (see SpaForwardController)
                        .requestMatchers(HttpMethod.GET, "/login", "/module/**", "/cands-transactions", "/cands-transactions/view", "/payments", "/scheme-files", "/upi-summary-bdf", "/reports", "/payment-files", "/accounting-ledger", "/accounting-entry",
                                "/exceptions", "/lifecycle", "/scheme-processor", "/executions", "/setup", "/qa-assist").permitAll()
                        .requestMatchers("/api/discovery", "/api/config/reload", "/api/audit", "/api/configuration/**").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.POST, "/api/environments/*/activate").hasAnyRole("QA_ANALYST", "ADMIN")
                        .requestMatchers(HttpMethod.POST, "/api/executions").hasAnyRole("QA_ANALYST", "ADMIN")
                        .requestMatchers(HttpMethod.PATCH, "/api/exceptions/**").hasAnyRole("QA_ANALYST", "ADMIN")
                        .requestMatchers("/api/exceptions/export").hasAnyRole("QA_ANALYST", "ADMIN")
                        .requestMatchers(HttpMethod.POST, "/api/qa-assist/**").hasAnyRole("QA_ANALYST", "ADMIN")
                        .requestMatchers(HttpMethod.GET, "/api/**").hasAnyRole("VIEWER", "QA_ANALYST", "ADMIN")
                        .anyRequest().denyAll())
                .httpBasic(b -> b.authenticationEntryPoint((req, res, ex) -> res.sendError(401)))
                .headers(h -> h.contentSecurityPolicy(c -> c.policyDirectives("default-src 'self'; style-src 'self' 'unsafe-inline'")));
        return http.build();
    }
}
