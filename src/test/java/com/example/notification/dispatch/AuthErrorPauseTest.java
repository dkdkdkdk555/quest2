package com.example.notification.dispatch;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * T8 401 (PRD 8.2): PENDING으로 되돌리고 attempt_count를 되돌리며 채널을 중지한다.
 * 중지된 채널은 집기에서 빠지고, 해제 후 다음 시도의 attempt_no는 겹치지 않는다.
 */
class AuthErrorPauseTest extends AbstractDispatchTest {

    @Test
    void authErrorRevertsAttemptAndPausesChannel() throws InterruptedException {
        VENDOR.stubFor(post(SEND_PATH).willReturn(aResponse().withStatus(401)));

        long id = accept("01011110008");
        startDispatcher("server-a");

        await().atMost(Duration.ofSeconds(10)).until(() -> attempts(id).size() == 1 && status(id).equals("PENDING"));
        assertThat(attempts(id)).containsExactly("1:AUTH_ERROR:401");
        assertThat(attemptCount(id)).isZero();

        Map<String, Object> control = jdbcTemplate.queryForMap("SELECT paused, reason, paused_at FROM channel_control WHERE channel = 'SMS'");
        assertThat(control.get("paused")).isEqualTo(true);
        assertThat(control.get("reason")).isEqualTo("AUTH_ERROR 401");
        assertThat(control.get("paused_at")).isNotNull();

        // 중지된 채널은 집지 않는다 (next_attempt_at = now()라 집기 대상이지만 제외됨)
        Thread.sleep(1000);
        assertThat(vendorRequests()).isEqualTo(1);
        assertThat(status(id)).isEqualTo("PENDING");

        // 운영자 해제 (README의 SQL) 후 업체 정상화 → 발송
        VENDOR.resetAll();
        VENDOR.stubFor(post(SEND_PATH).willReturn(aResponse().withStatus(200)));
        jdbcTemplate.update("UPDATE channel_control SET paused = false WHERE channel = 'SMS'");

        await().atMost(Duration.ofSeconds(10)).until(() -> status(id).equals("SENT"));
        assertThat(attempts(id)).containsExactly("1:AUTH_ERROR:401", "2:SUCCESS:-");
        assertThat(attemptCount(id)).isEqualTo(1);
    }
}
