package com.fintech.qa.csa.configuration;

import com.fintech.qa.csa.config.PlatformConfigLoader;
import com.fintech.qa.csa.execution.ExecutionService;
import com.fintech.qa.csa.source.ReadOnlyMongoGateway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Live sync: while the active environment has live sync on, the validation for today's business date (IST) is
 * re-run from the source database every N minutes, so the dashboard reflects the application as it changes.
 * Read-only on the source like every other run; it skips when nothing is connected, no mapping is loaded or a run is
 * already in progress.
 */
@Service
public class LiveSyncService {

    private static final Logger log = LoggerFactory.getLogger(LiveSyncService.class);
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private final EnvironmentService environments;
    private final ExecutionService executions;
    private final ReadOnlyMongoGateway gateway;
    private final PlatformConfigLoader config;
    private volatile Instant lastRun;
    private volatile String lastEnvironment;
    private volatile String lastSkip;

    public LiveSyncService(EnvironmentService environments, ExecutionService executions, ReadOnlyMongoGateway gateway,
                           PlatformConfigLoader config) {
        this.environments = environments;
        this.executions = executions;
        this.gateway = gateway;
        this.config = config;
    }

    /** Restores the saved active environment once the saved source / mapping have been restored. */
    @EventListener(ApplicationReadyEvent.class)
    @Order(100)
    public void restoreEnvironment() {
        environments.restore();
    }

    @Scheduled(fixedDelayString = "${platform.live-sync.check-ms:60000}", initialDelayString = "${platform.live-sync.initial-ms:30000}")
    public void tick() {
        EnvironmentService.LiveSync s = environments.liveSync();
        if (s == null || !s.enabled()) return;
        if (!s.code().equals(lastEnvironment)) lastRun = null;   // switched environment: sync now
        if (lastRun != null && lastRun.plusSeconds(s.intervalMinutes() * 60L).isAfter(Instant.now())) return;
        String skip = !gateway.isConfigured() ? "source database not connected"
                : config.getRawYaml() == null ? "no mapping configured"
                : executions.isRunning() ? "a validation is already running" : null;
        lastSkip = skip;
        if (skip != null) return;
        try {
            executions.start(LocalDate.now(IST), List.of(), "LIVE_SYNC", "live-sync");
            lastRun = Instant.now();
            lastEnvironment = s.code();
        } catch (RuntimeException e) {
            lastSkip = e.getMessage();
            log.warn("Live sync for {} not started: {}", s.code(), e.getMessage());
        }
    }

    public Map<String, Object> status() {
        EnvironmentService.LiveSync s = environments.liveSync();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("enabled", s != null && s.enabled());
        m.put("intervalMinutes", s == null ? null : s.intervalMinutes());
        boolean same = s != null && s.code().equals(lastEnvironment);
        m.put("lastRun", same ? lastRun : null);
        m.put("nextRun", same && lastRun != null && s.enabled() ? lastRun.plusSeconds(s.intervalMinutes() * 60L) : null);
        m.put("waitingFor", s != null && s.enabled() ? lastSkip : null);
        return m;
    }
}
