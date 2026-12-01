package com.example.notification.cleanup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.notification.AbstractIntegrationTest;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;

/**
 * notification.cleanup.enabled=true면 정리 작업이 스케줄로 돌고 ShedLock이 shedlock 테이블에 락을 잡는다.
 * 락은 DB 시각 기준이며 최소 10초 유지된다 (Q2).
 */
@SpringBootTest(properties = "notification.cleanup.enabled=true")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class CleanupScheduleTest extends AbstractIntegrationTest {

    @Test
    void scheduledCleanupTakesShedLock() {
        await().atMost(Duration.ofSeconds(10)).until(() -> jdbcTemplate.queryForObject(
                "SELECT count(*) FROM shedlock WHERE name = ?", Integer.class, CleanupJob.LOCK_NAME) == 1);

        Map<String, Object> lock = jdbcTemplate.queryForMap("""
                SELECT locked_by,
                       extract(epoch FROM lock_until - locked_at) AS held_seconds
                  FROM shedlock WHERE name = ?
                """, CleanupJob.LOCK_NAME);
        assertThat(lock.get("locked_by")).isNotNull();
        // 작업이 금방 끝나도 lockAtLeastFor(10초)만큼 락이 남는다
        assertThat(((Number) lock.get("held_seconds")).doubleValue()).isBetween(9.0, 11.0);
    }
}
