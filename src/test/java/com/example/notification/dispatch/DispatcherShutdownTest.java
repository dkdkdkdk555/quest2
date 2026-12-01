package com.example.notification.dispatch;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import org.junit.jupiter.api.Test;

/** 종료 처리 (PRD 6.6): 종료하면 더 집지 않고, 진행 중인 호출은 응답 타임아웃까지 기다린다. */
class DispatcherShutdownTest extends AbstractDispatchTest {

    @Test
    void stopWaitsForInFlightSendAndStopsPicking() throws InterruptedException {
        VENDOR.stubFor(post(SEND_PATH).willReturn(aResponse().withStatus(200).withFixedDelay(500)));

        long inFlight = accept("01011110020");
        ChannelDispatcher dispatcher = startDispatcher("server-a");

        // 업체 호출 중 (열린 시도가 있음)
        await().atMost(Duration.ofSeconds(5)).until(() -> jdbcTemplate.queryForObject(
                "SELECT count(*) FROM notification_attempt WHERE notification_id = ? AND finished_at IS NULL",
                Integer.class, inFlight) == 1);

        dispatcher.stop();

        // stop()이 돌아왔을 때 진행 중이던 발송은 끝나 있다
        assertThat(status(inFlight)).isEqualTo("SENT");

        // 종료 후에는 집지 않는다
        long afterStop = accept("01011110021");
        Thread.sleep(600);
        assertThat(status(afterStop)).isEqualTo("PENDING");
        assertThat(vendorRequests()).isEqualTo(1);
    }
}
