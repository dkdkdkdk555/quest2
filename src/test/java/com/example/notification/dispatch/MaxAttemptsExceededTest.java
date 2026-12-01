package com.example.notification.dispatch;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import org.junit.jupiter.api.Test;

/** T3 최대 재시도 초과 (PRD 8.1): 업체가 항상 503 → 5번 시도 후 FAILED, 6번째 호출 없음. */
class MaxAttemptsExceededTest extends AbstractDispatchTest {

    @Test
    void failsAfterFiveAttempts() throws InterruptedException {
        VENDOR.stubFor(post(SEND_PATH).willReturn(aResponse().withStatus(503)));

        long id = accept("01011110003");
        startDispatcher("server-a");

        await().atMost(Duration.ofSeconds(15)).until(() -> status(id).equals("FAILED"));
        assertThat(attemptCount(id)).isEqualTo(5);
        assertThat(attempts(id)).containsExactly(
                "1:RETRYABLE_ERROR:503",
                "2:RETRYABLE_ERROR:503",
                "3:RETRYABLE_ERROR:503",
                "4:RETRYABLE_ERROR:503",
                "5:RETRYABLE_ERROR:503");

        // 집기 주기(200ms)를 여러 번 지나도 다시 집히지 않는다
        Thread.sleep(1000);
        assertThat(vendorRequests()).isEqualTo(5);
    }
}
