package com.example.notification.dispatch;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.time.OffsetDateTime;
import org.junit.jupiter.api.Test;

/** T10 예약 발송 (PRD 8.2): scheduledAt 전에는 집히지 않고, 시각이 지나면 집힌다. */
class ScheduledDispatchTest extends AbstractDispatchTest {

    @Test
    void scheduledNotificationIsPickedOnlyAfterScheduledTime() throws InterruptedException {
        VENDOR.stubFor(post(SEND_PATH).willReturn(aResponse().withStatus(200)));

        long id = accept("01011110010", OffsetDateTime.now().plusSeconds(3));
        startDispatcher("server-a");

        Thread.sleep(1500);
        assertThat(status(id)).isEqualTo("PENDING");
        assertThat(vendorRequests()).isZero();

        await().atMost(Duration.ofSeconds(10)).until(() -> status(id).equals("SENT"));
        assertThat(jdbcTemplate.queryForObject("""
                SELECT a.started_at >= n.scheduled_at
                  FROM notification n JOIN notification_attempt a ON a.notification_id = n.id
                 WHERE n.id = ?
                """, Boolean.class, id)).isTrue();
    }
}
