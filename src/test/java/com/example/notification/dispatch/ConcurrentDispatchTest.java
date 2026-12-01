package com.example.notification.dispatch;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * T4 동시 처리 (PRD 8.1): 알림 300건을 서버 ID가 다른 디스패처 2개가 같은 DB에서 동시에 처리한다.
 * 업체 응답에 작은 지연을 둬 한쪽이 전부 가져가지 않게 한다 (R8).
 */
class ConcurrentDispatchTest extends AbstractDispatchTest {

    private static final int COUNT = 300;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void twoDispatchersProcessEachNotificationExactlyOnce() {
        VENDOR.stubFor(post(SEND_PATH).willReturn(aResponse().withStatus(200).withFixedDelay(20)
                .withBody("{\"messageId\":\"m\"}")));

        ChannelDispatcher serverA = startDispatcher("server-a");
        ChannelDispatcher serverB = startDispatcher("server-b");

        jdbcTemplate.update("""
                INSERT INTO notification (client_id, idempotency_key, channel, recipient, body, next_attempt_at)
                SELECT 't4', 'key-' || g, 'SMS', '010' || lpad(g::text, 8, '0'), '본문', now()
                  FROM generate_series(1, ?) g
                """, COUNT);

        await().atMost(Duration.ofSeconds(60)).until(() ->
                jdbcTemplate.queryForObject("SELECT count(*) FROM notification WHERE status = 'SENT'", Integer.class) == COUNT);

        // 300건 모두 SENT, 업체 요청 300번
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM notification", Integer.class)).isEqualTo(COUNT);
        assertThat(vendorRequests()).isEqualTo(COUNT);

        // 수신자별 요청 1번
        Map<String, Long> perRecipient = VENDOR.findAll(postRequestedFor(urlEqualTo(SEND_PATH))).stream()
                .map(request -> recipientOf(request.getBodyAsString()))
                .collect(Collectors.groupingBy(Function.identity(), Collectors.counting()));
        assertThat(perRecipient).hasSize(COUNT);
        assertThat(perRecipient.values()).containsOnly(1L);

        // 모든 알림의 시도 이력 1건
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM notification_attempt", Integer.class)).isEqualTo(COUNT);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM (SELECT notification_id FROM notification_attempt GROUP BY notification_id"
                        + " HAVING count(*) <> 1) t", Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM notification WHERE attempt_count <> 1", Integer.class)).isZero();

        // 두 서버가 모두 일부를 처리함
        assertThat(serverA.pickedTotal()).isPositive();
        assertThat(serverB.pickedTotal()).isPositive();
        assertThat(serverA.pickedTotal() + serverB.pickedTotal()).isEqualTo(COUNT);
    }

    private String recipientOf(String body) {
        try {
            return objectMapper.readTree(body).get("to").asText();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
