package com.example.notification.dispatch;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;

/**
 * notification.dispatch.enabled=true면 애플리케이션 기동과 함께 SMS 디스패처가 돈다.
 * 이 컨텍스트의 디스패처가 다른 테스트 데이터를 집지 않도록 클래스가 끝나면 컨텍스트를 닫는다.
 */
@SpringBootTest(properties = "notification.dispatch.enabled=true")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class DispatcherLifecycleTest extends AbstractDispatchTest {

    @Autowired
    private DispatcherLifecycle lifecycle;

    @Test
    void dispatcherStartsWithApplication() {
        VENDOR.stubFor(post(SEND_PATH).willReturn(aResponse().withStatus(200)));

        assertThat(lifecycle.isRunning()).isTrue();

        long id = accept("01011110030");
        await().atMost(Duration.ofSeconds(10)).until(() -> status(id).equals("SENT"));
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM notification_attempt WHERE notification_id = ?",
                Integer.class, id)).isEqualTo(1);
    }
}
