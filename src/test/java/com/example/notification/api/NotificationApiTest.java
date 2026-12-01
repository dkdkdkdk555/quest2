package com.example.notification.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.notification.AbstractIntegrationTest;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

/** 접수·조회 API의 검증·오류·조회 동작 (PRD 5장). */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class NotificationApiTest extends AbstractIntegrationTest {

    private static final String CLIENT = "order-service";

    @Autowired
    private TestRestTemplate restTemplate;

    @BeforeEach
    void setUp() {
        truncateTables();
    }

    // ---- 접수 ----

    @Test
    void acceptsNewNotification() {
        ResponseEntity<JsonNode> response = post(CLIENT, "key-1", smsBody());

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(response.getBody().get("status").asText()).isEqualTo("PENDING");
        assertThat(response.getBody().get("duplicate").asBoolean()).isFalse();
    }

    @Test
    void sameKeyWithDifferentBodyReturnsExistingNotification() {
        long id = post(CLIENT, "key-1", smsBody()).getBody().get("id").asLong();

        Map<String, Object> other = smsBody();
        other.put("body", "다른 본문");
        ResponseEntity<JsonNode> second = post(CLIENT, "key-1", other);

        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(second.getBody().get("id").asLong()).isEqualTo(id);
        assertThat(second.getBody().get("duplicate").asBoolean()).isTrue();
        assertThat(jdbcTemplate.queryForObject("SELECT body FROM notification WHERE id = ?", String.class, id))
                .isEqualTo("주문하신 상품이 발송되었습니다.");
    }

    @Test
    void sameKeyFromDifferentClientsIsSeparate() {
        long first = post("service-a", "key-1", smsBody()).getBody().get("id").asLong();
        ResponseEntity<JsonNode> second = post("service-b", "key-1", smsBody());

        assertThat(second.getBody().get("id").asLong()).isNotEqualTo(first);
        assertThat(second.getBody().get("duplicate").asBoolean()).isFalse();
    }

    @Test
    void missingHeadersReturnMissingHeader() {
        assertError(post(null, "key-1", smsBody()), HttpStatus.BAD_REQUEST, "MISSING_HEADER");
        assertError(post(CLIENT, null, smsBody()), HttpStatus.BAD_REQUEST, "MISSING_HEADER");
    }

    @Test
    void headerLengthViolationReturnsInvalidRequest() {
        assertError(post("c".repeat(51), "key-1", smsBody()), HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
        assertError(post(CLIENT, "k".repeat(201), smsBody()), HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
        assertError(post("", "key-1", smsBody()), HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
    }

    @Test
    void fieldViolationsReturnInvalidRequest() {
        assertError(post(CLIENT, "k1", with("recipient", null)), HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
        assertError(post(CLIENT, "k2", with("recipient", "")), HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
        assertError(post(CLIENT, "k3", with("recipient", "1".repeat(513))), HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
        assertError(post(CLIENT, "k4", with("title", "t".repeat(201))), HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
        assertError(post(CLIENT, "k5", with("body", null)), HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
        assertError(post(CLIENT, "k6", with("body", "")), HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
        assertError(post(CLIENT, "k7", with("scheduledAt", "2026-12-02T09:00:00")), HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM notification", Integer.class)).isZero();
    }

    @Test
    void emailAndPushReturnUnsupportedChannel() {
        assertError(post(CLIENT, "k1", with("channel", "EMAIL")), HttpStatus.BAD_REQUEST, "UNSUPPORTED_CHANNEL");
        assertError(post(CLIENT, "k2", with("channel", "PUSH")), HttpStatus.BAD_REQUEST, "UNSUPPORTED_CHANNEL");
    }

    @Test
    void unknownOrMissingChannelReturnsInvalidRequest() {
        assertError(post(CLIENT, "k1", with("channel", "FAX")), HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
        assertError(post(CLIENT, "k2", with("channel", "sms")), HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
        assertError(post(CLIENT, "k3", with("channel", null)), HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
    }

    // ---- 조회 ----

    @Test
    void getReturnsStatusAndEmptyAttempts() {
        long id = post(CLIENT, "key-1", smsBody()).getBody().get("id").asLong();

        ResponseEntity<JsonNode> response = get(CLIENT, id);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode body = response.getBody();
        assertThat(body.get("id").asLong()).isEqualTo(id);
        assertThat(body.get("channel").asText()).isEqualTo("SMS");
        assertThat(body.get("recipient").asText()).isEqualTo("01012345678");
        assertThat(body.get("status").asText()).isEqualTo("PENDING");
        assertThat(body.get("attemptCount").asInt()).isZero();
        assertThat(body.get("scheduledAt").isNull()).isTrue();
        assertThat(body.get("attempts").isArray()).isTrue();
        assertThat(body.get("attempts")).isEmpty();
        // 시각은 +09:00 오프셋으로 나간다 (Q6)
        assertThat(body.get("createdAt").asText()).endsWith("+09:00");
        assertThat(body.get("nextAttemptAt").asText()).endsWith("+09:00");
    }

    @Test
    void scheduledAtBecomesNextAttemptAt() {
        OffsetDateTime scheduledAt = OffsetDateTime.now(ZoneOffset.UTC).plusDays(1).withNano(0);
        long id = post(CLIENT, "key-1", with("scheduledAt", scheduledAt.toString())).getBody().get("id").asLong();

        JsonNode body = get(CLIENT, id).getBody();

        assertThat(OffsetDateTime.parse(body.get("scheduledAt").asText())).isEqualTo(scheduledAt);
        assertThat(OffsetDateTime.parse(body.get("nextAttemptAt").asText())).isEqualTo(scheduledAt);
    }

    @Test
    void getFromOtherClientOrUnknownIdReturnsNotFound() {
        long id = post(CLIENT, "key-1", smsBody()).getBody().get("id").asLong();

        assertError(get("other-service", id), HttpStatus.NOT_FOUND, "NOT_FOUND");
        assertError(get(CLIENT, id + 1000), HttpStatus.NOT_FOUND, "NOT_FOUND");
    }

    @Test
    void getWithoutClientIdReturnsMissingHeader() {
        assertError(get(null, 1), HttpStatus.BAD_REQUEST, "MISSING_HEADER");
    }

    // ---- helpers ----

    private static Map<String, Object> smsBody() {
        Map<String, Object> body = new HashMap<>();
        body.put("channel", "SMS");
        body.put("recipient", "01012345678");
        body.put("title", null);
        body.put("body", "주문하신 상품이 발송되었습니다.");
        return body;
    }

    private static Map<String, Object> with(String field, Object value) {
        Map<String, Object> body = smsBody();
        body.put(field, value);
        return body;
    }

    private ResponseEntity<JsonNode> post(String clientId, String idempotencyKey, Map<String, Object> body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (clientId != null) {
            headers.set("X-Client-Id", clientId);
        }
        if (idempotencyKey != null) {
            headers.set("Idempotency-Key", idempotencyKey);
        }
        return restTemplate.postForEntity("/notifications", new HttpEntity<>(body, headers), JsonNode.class);
    }

    private ResponseEntity<JsonNode> get(String clientId, long id) {
        HttpHeaders headers = new HttpHeaders();
        if (clientId != null) {
            headers.set("X-Client-Id", clientId);
        }
        return restTemplate.exchange("/notifications/" + id, HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);
    }

    private static void assertError(ResponseEntity<JsonNode> response, HttpStatus status, String code) {
        assertThat(response.getStatusCode()).isEqualTo(status);
        assertThat(response.getBody().get("code").asText()).isEqualTo(code);
        assertThat(response.getBody().get("message").asText()).isNotBlank();
    }
}
