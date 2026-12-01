package com.example.notification.dispatch;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.notification.AbstractIntegrationTest;
import com.example.notification.domain.AttemptResult;
import com.example.notification.domain.NotificationStatus;
import com.example.notification.vendor.Classification;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * T7 소유권 상실 (PRD 8.2): 다른 lock_token으로 ③ 결과 기록 → 알림 UPDATE 0행, 상태 그대로.
 * 시도 이력은 남긴다 (PRD 6.3-4).
 */
@SpringBootTest
class OwnershipLossTest extends AbstractIntegrationTest {

    @Autowired
    private DeliveryRecorder recorder;

    private final UUID ownerToken = UUID.randomUUID();
    private final UUID staleToken = UUID.randomUUID();
    private long id;

    @BeforeEach
    void setUp() {
        truncateTables();
        // 다른 스레드(owner)가 처리 중인 알림과 열린 시도
        id = jdbcTemplate.queryForObject("""
                INSERT INTO notification (client_id, idempotency_key, channel, recipient, body, next_attempt_at,
                                          status, attempt_count, lock_token, locked_by, locked_until)
                VALUES ('t7', 'key-1', 'SMS', '01011110007', '본문', now(),
                        'PROCESSING', 1, ?, 'server-a', now() + interval '60 seconds')
                RETURNING id
                """, Long.class, ownerToken);
        jdbcTemplate.update("INSERT INTO notification_attempt (notification_id, attempt_no) VALUES (?, 1)", id);
    }

    @Test
    void recordWithStaleTokenDoesNotChangeNotification() {
        boolean owned = recorder.record(id, staleToken, 1,
                new Classification(AttemptResult.SUCCESS, null), new Decision(NotificationStatus.SENT, null));

        assertThat(owned).isFalse();
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT status, lock_token, locked_by FROM notification WHERE id = ?", id);
        assertThat(row.get("status")).isEqualTo("PROCESSING");
        assertThat(row.get("lock_token")).isEqualTo(ownerToken);
        assertThat(row.get("locked_by")).isEqualTo("server-a");
        // 시도 이력은 남는다
        assertThat(jdbcTemplate.queryForObject(
                "SELECT result FROM notification_attempt WHERE notification_id = ? AND attempt_no = 1", String.class, id))
                .isEqualTo("SUCCESS");
    }

    @Test
    void claimWithStaleTokenIsRejectedWithoutRecordingAttempt() {
        assertThat(recorder.claim(id, staleToken)).isEmpty();

        assertThat(jdbcTemplate.queryForObject("SELECT attempt_count FROM notification WHERE id = ?", Integer.class, id))
                .isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM notification_attempt WHERE notification_id = ?", Integer.class, id)).isEqualTo(1);
    }

    @Test
    void authErrorWithStaleTokenDoesNotRevertNotification() {
        boolean owned = recorder.recordAuthError(com.example.notification.domain.Channel.SMS, id, staleToken, 1,
                new Classification(AttemptResult.AUTH_ERROR, "401"));

        assertThat(owned).isFalse();
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM notification WHERE id = ?", String.class, id))
                .isEqualTo("PROCESSING");
        assertThat(jdbcTemplate.queryForObject("SELECT attempt_count FROM notification WHERE id = ?", Integer.class, id))
                .isEqualTo(1);
    }
}
