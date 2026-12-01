package com.example.notification.cleanup;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.notification.AbstractIntegrationTest;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * T6 정리 작업 (PRD 8.2): 리스가 끝난 PROCESSING 2건 → 열린 시도 있음은 UNKNOWN(+시도 LEASE_EXPIRED),
 * 없음은 PENDING. 리스가 남은 건은 건드리지 않는다.
 * test 프로필은 자동 디스패처·스케줄을 꺼서 PENDING으로 돌아간 건이 바로 집히지 않는다.
 */
@SpringBootTest
class CleanupJobTest extends AbstractIntegrationTest {

    @Autowired
    private CleanupService cleanupService;

    private long callInFlight;    // A: 호출 중 다운 (열린 시도 있음)
    private long beforeCall;      // B: 호출 전 다운 (이전 시도는 끝남, 열린 시도 없음)
    private long leaseAlive;      // C: 리스 유효

    @BeforeEach
    void setUp() {
        truncateTables();
        callInFlight = insertProcessing("key-a", "now() - interval '1 second'");
        jdbcTemplate.update("INSERT INTO notification_attempt (notification_id, attempt_no) VALUES (?, 1)", callInFlight);

        beforeCall = insertProcessing("key-b", "now() - interval '1 second'");
        jdbcTemplate.update("""
                INSERT INTO notification_attempt (notification_id, attempt_no, finished_at, result, error_code)
                VALUES (?, 1, now(), 'RETRYABLE_ERROR', '503')
                """, beforeCall);

        leaseAlive = insertProcessing("key-c", "now() + interval '60 seconds'");
        jdbcTemplate.update("INSERT INTO notification_attempt (notification_id, attempt_no) VALUES (?, 1)", leaseAlive);
    }

    @Test
    void reclaimsExpiredLeases() {
        CleanupResult result = cleanupService.run();

        assertThat(result.toUnknown()).containsExactly(callInFlight);
        assertThat(result.toPending()).containsExactly(beforeCall);

        // A → UNKNOWN, 열린 시도는 LEASE_EXPIRED로 닫힘
        assertReleased(callInFlight, "UNKNOWN");
        Map<String, Object> attemptA = attempt(callInFlight, 1);
        assertThat(attemptA.get("result")).isEqualTo("LEASE_EXPIRED");
        assertThat(attemptA.get("finished_at")).isNotNull();

        // B → PENDING, 끝난 시도는 그대로
        assertReleased(beforeCall, "PENDING");
        assertThat(attempt(beforeCall, 1).get("result")).isEqualTo("RETRYABLE_ERROR");

        // C → 변화 없음
        Map<String, Object> c = jdbcTemplate.queryForMap(
                "SELECT status, lock_token FROM notification WHERE id = ?", leaseAlive);
        assertThat(c.get("status")).isEqualTo("PROCESSING");
        assertThat(c.get("lock_token")).isNotNull();
        assertThat(attempt(leaseAlive, 1).get("finished_at")).isNull();
    }

    @Test
    void secondRunFindsNothing() {
        cleanupService.run();

        CleanupResult second = cleanupService.run();

        assertThat(second.toUnknown()).isEmpty();
        assertThat(second.toPending()).isEmpty();
    }

    private long insertProcessing(String key, String lockedUntil) {
        return jdbcTemplate.queryForObject("""
                INSERT INTO notification (client_id, idempotency_key, channel, recipient, body, next_attempt_at,
                                          status, attempt_count, lock_token, locked_by, locked_until)
                VALUES ('t6', ?, 'SMS', '01011110006', '본문', now(),
                        'PROCESSING', 1, ?, 'server-a', %s)
                RETURNING id
                """.formatted(lockedUntil), Long.class, key, UUID.randomUUID());
    }

    private void assertReleased(long id, String status) {
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT status, lock_token, locked_by, locked_until FROM notification WHERE id = ?", id);
        assertThat(row.get("status")).isEqualTo(status);
        assertThat(row.get("lock_token")).isNull();
        assertThat(row.get("locked_by")).isNull();
        assertThat(row.get("locked_until")).isNull();
    }

    private Map<String, Object> attempt(long id, int attemptNo) {
        return jdbcTemplate.queryForMap(
                "SELECT result, finished_at FROM notification_attempt WHERE notification_id = ? AND attempt_no = ?",
                id, attemptNo);
    }
}
