package com.example.notification.dispatch;

import com.example.notification.domain.Channel;
import java.time.Duration;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 발송 처리 설정 (PRD 6.1).
 *
 * @param enabled      자동 디스패처 기동 여부. fake-vendor 프로필과 테스트에서 끈다
 * @param pollInterval 집기 주기 (1초)
 * @param lease        리스 (60초, 집을 때와 호출 직전)
 * @param maxAttempts  최대 시도 횟수 (5회)
 * @param backoff      재시도 간격: base × 2^(attempt_count − 1), 상한 max, 지터 ±jitter
 * @param threads      채널별 발송 스레드 수 (SMS 22)
 */
@ConfigurationProperties("notification.dispatch")
public record DispatchProperties(
        boolean enabled,
        Duration pollInterval,
        Duration lease,
        int maxAttempts,
        Backoff backoff,
        Map<Channel, Integer> threads) {

    public record Backoff(Duration base, Duration max, double jitter) {
    }
}
