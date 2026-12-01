package com.example.notification.fakevendor;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;

/** fake-vendor 프로필: DB 없이 뜨고, 설정 변경·집계가 PRD 7장대로 동작한다. */
@ActiveProfiles("fake-vendor")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class FakeSmsControllerTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private ApplicationContext context;

    @BeforeEach
    void setUp() {
        // 지연이 걸리지 않게 실패·지연·타임아웃 확률을 0으로 둔다
        putConfig(Map.of("failureRate", 0, "slowRate", 0, "timeoutRate", 0));
    }

    @Test
    void startsWithoutDatabase() {
        assertThat(context.getBeanNamesForType(DataSource.class)).isEmpty();
    }

    @Test
    void defaultConfigMatchesPrd() {
        putConfig(Map.of());

        JsonNode config = restTemplate.getForObject("/fake-sms/config", JsonNode.class);

        assertThat(config.get("failureRate").asDouble()).isEqualTo(0.2);
        assertThat(config.get("slowRate").asDouble()).isEqualTo(0.1);
        assertThat(config.get("slowDelayMs").asLong()).isEqualTo(5000);
        assertThat(config.get("timeoutRate").asDouble()).isEqualTo(0.02);
        assertThat(config.get("forcedStatus").isNull()).isTrue();
    }

    @Test
    void successReturnsMessageId() {
        ResponseEntity<JsonNode> response = send(uniqueRecipient());

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody().get("messageId").asText()).isNotBlank();
    }

    @Test
    void forcedStatusAppliesToAllRequestsUntilRemoved() {
        putConfig(Map.of("failureRate", 0, "slowRate", 0, "timeoutRate", 0, "forcedStatus", 401));
        assertThat(send(uniqueRecipient()).getStatusCode().value()).isEqualTo(401);
        assertThat(send(uniqueRecipient()).getStatusCode().value()).isEqualTo(401);

        putConfig(Map.of("failureRate", 0, "slowRate", 0, "timeoutRate", 0));
        assertThat(send(uniqueRecipient()).getStatusCode().value()).isEqualTo(200);
    }

    @Test
    void failureRateOneAlwaysReturns503() {
        putConfig(Map.of("failureRate", 1, "slowRate", 0, "timeoutRate", 0));

        assertThat(send(uniqueRecipient()).getStatusCode().value()).isEqualTo(503);
    }

    @Test
    void statsCountOnlySuccessfulRequestsPerRecipient() {
        String recipient = uniqueRecipient();
        long totalBefore = stats().get("total").asLong();

        send(recipient);
        send(recipient);
        putConfig(Map.of("failureRate", 1, "slowRate", 0, "timeoutRate", 0));
        send(recipient);   // 503은 집계하지 않는다 (Q3)

        JsonNode stats = stats();
        assertThat(stats.get("byRecipient").get(recipient).asLong()).isEqualTo(2);
        assertThat(stats.get("total").asLong()).isEqualTo(totalBefore + 2);
    }

    @Test
    void invalidConfigIsRejected() {
        ResponseEntity<JsonNode> response = restTemplate.exchange("/fake-sms/config", HttpMethod.PUT,
                new HttpEntity<>(Map.of("failureRate", 1.5)), JsonNode.class);

        assertThat(response.getStatusCode().value()).isEqualTo(400);
    }

    private ResponseEntity<JsonNode> send(String to) {
        return restTemplate.postForEntity("/fake-sms/send", Map.of("to", to, "text", "본문"), JsonNode.class);
    }

    private void putConfig(Map<String, Object> config) {
        restTemplate.put("/fake-sms/config", config);
    }

    private JsonNode stats() {
        return restTemplate.getForObject("/fake-sms/stats", JsonNode.class);
    }

    private static String uniqueRecipient() {
        return "010" + UUID.randomUUID().toString().substring(0, 8);
    }
}
