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
