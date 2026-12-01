package com.example.notification.dispatch;

import com.example.notification.domain.AttemptResult;
import com.example.notification.domain.NotificationStatus;
import java.util.concurrent.ThreadLocalRandom;
import java.util.random.RandomGenerator;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 분류 결과와 시도 횟수로 다음 상태를 정한다 (PRD 6.4, 6.1).
 *
 * <pre>
 * SUCCESS                              → SENT
 * RETRYABLE_ERROR, attempt_count &lt; 5  → PENDING (백오프 후)
 * RETRYABLE_ERROR, attempt_count = 5  → FAILED
 * INVALID_REQUEST                      → FAILED
 * RESPONSE_TIMEOUT                     → UNKNOWN (자동 재발송 안 함)
 * AUTH_ERROR                           → 별도 경로 (되돌림 + 채널 중지)
 * </pre>
 *
 * 백오프: base × 2^(attempt_count − 1)에 지터 ±jitter를 곱한 뒤 상한 max로 자른다.
 * 지터를 먼저 곱해야 대기가 상한을 넘지 않는다. 기본값이면 30초 → 1분 → 2분 → 4분 (각 ±20%, 최대 5분).
 * 자바는 "몇 초 뒤"만 정하고, 시각 계산은 DB의 now()가 한다.
 */
@Component
public class RetryPolicy {

    private final int maxAttempts;
    private final DispatchProperties.Backoff backoff;
    private final RandomGenerator random;

    @Autowired
    public RetryPolicy(DispatchProperties properties) {
        this(properties.maxAttempts(), properties.backoff(), ThreadLocalRandom.current());
    }

    public RetryPolicy(int maxAttempts, DispatchProperties.Backoff backoff, RandomGenerator random) {
        this.maxAttempts = maxAttempts;
        this.backoff = backoff;
        this.random = random;
    }

    public Decision decide(AttemptResult result, int attemptCount) {
        return switch (result) {
            case SUCCESS -> new Decision(NotificationStatus.SENT, null);
            case RETRYABLE_ERROR -> attemptCount >= maxAttempts
                    ? new Decision(NotificationStatus.FAILED, null)
                    : new Decision(NotificationStatus.PENDING, backoffSeconds(attemptCount));
            case INVALID_REQUEST -> new Decision(NotificationStatus.FAILED, null);
            case RESPONSE_TIMEOUT -> new Decision(NotificationStatus.UNKNOWN, null);
            case AUTH_ERROR, LEASE_EXPIRED ->
                    throw new IllegalArgumentException(result + "는 재시도 정책으로 정하지 않는다");
        };
    }

    int backoffSeconds(int attemptCount) {
        double baseSeconds = backoff.base().toMillis() / 1000.0;
        double maxSeconds = backoff.max().toMillis() / 1000.0;
        double delay = baseSeconds * Math.pow(2, attemptCount - 1);
        // ThreadLocalRandom은 호출한 스레드의 것을 써야 하므로 기본 생성자에서는 매번 current()를 쓴다
        RandomGenerator r = random instanceof ThreadLocalRandom ? ThreadLocalRandom.current() : random;
        double factor = 1 + (r.nextDouble() * 2 - 1) * backoff.jitter();
        // 지터를 곱한 뒤 상한으로 자른다. 반올림한 값도 상한(초 단위 내림)을 넘지 않게 정수로 비교한다
        return (int) Math.min(Math.round(delay * factor), (long) Math.floor(maxSeconds));
    }
}
