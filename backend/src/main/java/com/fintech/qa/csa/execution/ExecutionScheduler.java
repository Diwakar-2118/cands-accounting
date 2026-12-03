package com.fintech.qa.csa.execution;

import com.fintech.qa.csa.config.PlatformConfigLoader;
import com.fintech.qa.csa.config.PlatformProperties;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

/**
 * Scheduled execution. Cron comes from platform.schedule.cron (PLATFORM_SCHEDULE_CRON); "-" disables it.
 * Event-driven triggers (after file processing / reconciliation / accounting) call POST /api/executions with a
 * trigger name from the upstream job (e.g. Jenkins).
 */
@Component
public class ExecutionScheduler {

    private final ExecutionService service;
    private final PlatformProperties props;
    private final PlatformConfigLoader config;

    public ExecutionScheduler(ExecutionService service, PlatformProperties props, PlatformConfigLoader config) {
        this.service = service;
        this.props = props;
        this.config = config;
    }

    @Scheduled(cron = "${platform.schedule.cron:-}", zone = "${platform.schedule.zone:UTC}")
    public void scheduled() {
        ZoneId zone = ZoneId.of(config.get().businessTimezone);
        LocalDate bd = LocalDate.now(zone).minusDays(props.getSchedule().getBusinessDateOffsetDays());
        service.runSync(bd, List.of(), "SCHEDULED", "scheduler");
    }
}
