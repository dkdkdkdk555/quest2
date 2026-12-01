package com.example.notification.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.notification.AbstractIntegrationTest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * T1 중복 요청 (PRD 8.1).
 * 같은 (X-Client-Id, Idempotency-Key)로 10개 스레드가 동시에 접수해도 알림은 1건만 생긴다.
 * 실제 HTTP로 호출해 Tomcat 요청 스레드끼리 동시에 INSERT가 일어나게 한다.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class IdempotencyConcurrencyTest extends AbstractIntegrationTest {

    private static final int THREADS = 10;

    @Autowired
    private TestRestTemplate restTemplate;

    @BeforeEach
    void setUp() {
        truncateTables();
    }

    @Test
    void concurrentDuplicateRequestsCreateOneNotification() throws Exception {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-Client-Id", "order-service");
        headers.set("Idempotency-Key", "order-12345:shipped:sms");
        Map<String, Object> body = Map.of(
                "channel", "SMS",
                "recipient", "01012345678",
                "body", "주문하신 상품이 발송되었습니다.");
        HttpEntity<Map<String, Object>> request = new HttpEntity<>(body, headers);

        CountDownLatch ready = new CountDownLatch(THREADS);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<ResponseEntity<AcceptResponse>>> futures = new ArrayList<>();
        try (ExecutorService executor = Executors.newFixedThreadPool(THREADS)) {
            for (int i = 0; i < THREADS; i++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    return restTemplate.postForEntity("/notifications", request, AcceptResponse.class);
                }));
            }
            ready.await();
            start.countDown();

            List<ResponseEntity<AcceptResponse>> responses = new ArrayList<>();
            for (Future<ResponseEntity<AcceptResponse>> future : futures) {
                responses.add(future.get());
            }

            assertThat(responses).allSatisfy(r -> assertThat(r.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED));
            assertThat(responses).extracting(r -> r.getBody().id()).containsOnly(responses.get(0).getBody().id());
            assertThat(responses).filteredOn(r -> !r.getBody().duplicate()).hasSize(1);
        }

        Integer rows = jdbcTemplate.queryForObject("SELECT count(*) FROM notification", Integer.class);
        assertThat(rows).isEqualTo(1);
    }
}
