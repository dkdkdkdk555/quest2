package com.example.notification.cleanup;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 정리 작업 스케줄 (PRD 6.5). 30초마다, ShedLock으로 서버 한 대만 실행한다.
 * 락 유지: 최대 25초, 최소 10초 (Q2). 작업이 금방 끝나도 10초 동안은 다른 서버가 같은 작업을 다시 돌리지 않는다.
 */
@Profile("!fake-vendor")
@ConditionalOnProperty(prefix = "notification.cleanup", name = "enabled", havingValue = "true")
@Component
public class CleanupJob {

    static final String LOCK_NAME = "notification-cleanup";

    private final CleanupService cleanupService;

    public CleanupJob(CleanupService cleanupService) {
        this.cleanupService = cleanupService;
    }

    @Scheduled(fixedDelayString = "${notification.cleanup.interval}")
    @SchedulerLock(name = LOCK_NAME, lockAtMostFor = "PT25S", lockAtLeastFor = "PT10S")
    public void run() {
        cleanupService.run();
    }
}
