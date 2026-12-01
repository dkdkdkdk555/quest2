package com.example.notification.dispatch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.notification.domain.AttemptResult;
import com.example.notification.domain.NotificationStatus;
import java.time.Duration;
import java.util.random.RandomGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** 재시도 정책 (PRD 6.1·6.4): 결과별 다음 상태, 지수 백오프 30초 → 1분 → 2분 → 4분, 상한 5분, 지터 ±20%. */
class RetryPolicyTest {

    private static final DispatchProperties.Backoff PRD_BACKOFF =
            new DispatchProperties.Backoff(Duration.ofSeconds(30), Duration.ofMinutes(5), 0.2);

    private final RetryPolicy noJitter = new RetryPolicy(5,
            new DispatchProperties.Backoff(Duration.ofSeconds(30), Duration.ofMinutes(5), 0.0), RandomGenerator.getDefault());

    @Test
    void nextStatusByResult() {
        assertThat(noJitter.decide(AttemptResult.SUCCESS, 1)).isEqualTo(new Decision(NotificationStatus.SENT, null));
        assertThat(noJitter.decide(AttemptResult.INVALID_REQUEST, 1)).isEqualTo(new Decision(NotificationStatus.FAILED, null));
        assertThat(noJitter.decide(AttemptResult.RESPONSE_TIMEOUT, 1)).isEqualTo(new Decision(NotificationStatus.UNKNOWN, null));
        assertThat(noJitter.decide(AttemptResult.RETRYABLE_ERROR, 4).nextStatus()).isEqualTo(NotificationStatus.PENDING);
        assertThat(noJitter.decide(AttemptResult.RETRYABLE_ERROR, 5)).isEqualTo(new Decision(NotificationStatus.FAILED, null));
    }

    @Test
    void authErrorIsNotDecidedByPolicy() {
        assertThatThrownBy(() -> noJitter.decide(AttemptResult.AUTH_ERROR, 1)).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest(name = "attempt_count={0} → {1}초")
    @CsvSource({"1, 30", "2, 60", "3, 120", "4, 240", "5, 300", "6, 300"})
    void exponentialBackoffWithCap(int attemptCount, int expectedSeconds) {
        assertThat(noJitter.backoffSeconds(attemptCount)).isEqualTo(expectedSeconds);
    }

    @Test
    void jitterStaysWithinTwentyPercent() {
        RetryPolicy lowest = new RetryPolicy(5, PRD_BACKOFF, fixedRandom(0.0));
        RetryPolicy highest = new RetryPolicy(5, PRD_BACKOFF, fixedRandom(0.999999));

        assertThat(lowest.backoffSeconds(1)).isEqualTo(24);    // 30 × 0.8
        assertThat(highest.backoffSeconds(1)).isEqualTo(36);   // 30 × 1.2
        assertThat(lowest.backoffSeconds(4)).isEqualTo(192);   // 240 × 0.8
        assertThat(highest.backoffSeconds(4)).isEqualTo(288);  // 240 × 1.2
    }

    // ---- 상한 경계: 지터를 곱한 뒤 상한으로 자른다 ----

    @Test
    void jitterNeverPushesDelayAboveCap() {
        // 상한에 걸린 시도(5회째: 30 × 2^4 = 480초)에서 지터 +20%가 붙어도 300초를 넘지 않는다
        // (상한으로 먼저 자르고 지터를 곱하면 300 × 1.2 = 360초가 된다)
        RetryPolicy highest = new RetryPolicy(5, PRD_BACKOFF, fixedRandom(0.999999));
        RetryPolicy lowest = new RetryPolicy(5, PRD_BACKOFF, fixedRandom(0.0));

        assertThat(highest.backoffSeconds(5)).isEqualTo(300);
        assertThat(lowest.backoffSeconds(5)).isEqualTo(300);   // 480 × 0.8 = 384 → 300
    }

    @Test
    void jitterAboveCapIsClippedButBelowCapIsKept() {
        // 지터 전 값은 상한 아래지만 지터를 곱하면 넘는 경우: 250초 × 1.2 = 300, 260초 × 1.2 = 312 → 300
        DispatchProperties.Backoff nearCap = new DispatchProperties.Backoff(
                Duration.ofSeconds(260), Duration.ofMinutes(5), 0.2);

        assertThat(new RetryPolicy(5, nearCap, fixedRandom(0.999999)).backoffSeconds(1)).isEqualTo(300);
        assertThat(new RetryPolicy(5, nearCap, fixedRandom(0.0)).backoffSeconds(1)).isEqualTo(208);  // 260 × 0.8
        assertThat(new RetryPolicy(5, nearCap, fixedRandom(0.5)).backoffSeconds(1)).isEqualTo(260);  // 지터 0
    }

    @Test
    void delayExactlyAtCapAfterJitterIsAllowed() {
        // 250초 × 1.2 = 300초 — 상한과 같으면 그대로
        DispatchProperties.Backoff atCap = new DispatchProperties.Backoff(
                Duration.ofSeconds(250), Duration.ofMinutes(5), 0.2);

        assertThat(new RetryPolicy(5, atCap, fixedRandom(0.999999)).backoffSeconds(1)).isEqualTo(300);
    }

    @ParameterizedTest(name = "attempt_count={0}, 난수={1}")
    @CsvSource({
            "1, 0.0", "1, 0.999999", "4, 0.999999", "5, 0.0", "5, 0.999999",
            "6, 0.5", "10, 0.999999", "40, 0.999999"})
    void delayNeverExceedsCap(int attemptCount, double randomValue) {
        int seconds = new RetryPolicy(5, PRD_BACKOFF, fixedRandom(randomValue)).backoffSeconds(attemptCount);

        assertThat(seconds).isBetween(0, 300);
    }

    @Test
    void zeroBaseMeansImmediateRetry() {
        RetryPolicy zero = new RetryPolicy(5, new DispatchProperties.Backoff(Duration.ZERO, Duration.ZERO, 0.0),
                RandomGenerator.getDefault());

        assertThat(zero.decide(AttemptResult.RETRYABLE_ERROR, 1)).isEqualTo(new Decision(NotificationStatus.PENDING, 0));
    }

    private static RandomGenerator fixedRandom(double value) {
        return new RandomGenerator() {
            @Override
            public long nextLong() {
                return 0;
            }

            @Override
            public double nextDouble() {
                return value;
            }
        };
    }
}
