package com.example.notification.dispatch;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import org.junit.jupiter.api.Test;

/** T2 실패 후 재시도 성공 (PRD 8.1): 업체가 503 → 503 → 200. */
class RetryThenSuccessTest extends AbstractDispatchTest {

    @Test
    void succeedsOnThirdAttempt() {
        VENDOR.stubFor(post(SEND_PATH).inScenario("retry").whenScenarioStateIs(STARTED)
                .willReturn(aResponse().withStatus(503)).willSetStateTo("second"));
        VENDOR.stubFor(post(SEND_PATH).inScenario("retry").whenScenarioStateIs("second")
                .willReturn(aResponse().withStatus(503)).willSetStateTo("third"));
        VENDOR.stubFor(post(SEND_PATH).inScenario("retry").whenScenarioStateIs("third")
                .willReturn(aResponse().withStatus(200).withBody("{\"messageId\":\"m-1\"}")));

        long id = accept("01011110002");
        startDispatcher("server-a");

        await().atMost(Duration.ofSeconds(10)).until(() -> status(id).equals("SENT"));
        assertThat(attemptCount(id)).isEqualTo(3);
        assertThat(attempts(id)).containsExactly(
                "1:RETRYABLE_ERROR:503",
                "2:RETRYABLE_ERROR:503",
                "3:SUCCESS:-");
        assertThat(vendorRequests()).isEqualTo(3);
    }
}
