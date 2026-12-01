package com.example.notification.dispatch;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import org.junit.jupiter.api.Test;

/** T5 응답 타임아웃 (PRD 8.2): 응답 타임아웃(1초)보다 늦게 응답 → UNKNOWN, 이후 다시 집히지 않음. */
class ResponseTimeoutTest extends AbstractDispatchTest {

    @Test
    void slowResponseBecomesUnknownAndIsNotRetried() throws InterruptedException {
        VENDOR.stubFor(post(SEND_PATH).willReturn(aResponse().withStatus(200).withFixedDelay(2000)));

        long id = accept("01011110005");
        startDispatcher("server-a");

        await().atMost(Duration.ofSeconds(10)).until(() -> status(id).equals("UNKNOWN"));
        assertThat(attempts(id)).containsExactly("1:RESPONSE_TIMEOUT:READ_TIMEOUT");
        assertThat(attemptCount(id)).isEqualTo(1);

        Thread.sleep(1000);
        assertThat(status(id)).isEqualTo("UNKNOWN");
        assertThat(vendorRequests()).isEqualTo(1);
    }
}
