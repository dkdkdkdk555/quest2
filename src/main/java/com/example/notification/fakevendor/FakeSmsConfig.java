package com.example.notification.fakevendor;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.PositiveOrZero;

/**
 * 가짜 업체 동작 설정 (PRD 7.2).
 * PUT은 전체 교체이며, 빠진 필드는 기본값이 된다 (forcedStatus를 빼면 해제).
 */
public record FakeSmsConfig(
        @DecimalMin("0.0") @DecimalMax("1.0") Double failureRate,
        @DecimalMin("0.0") @DecimalMax("1.0") Double slowRate,
        @PositiveOrZero Long slowDelayMs,
        @DecimalMin("0.0") @DecimalMax("1.0") Double timeoutRate,
        @Min(100) @Max(599) Integer forcedStatus) {

    static final double DEFAULT_FAILURE_RATE = 0.2;
    static final double DEFAULT_SLOW_RATE = 0.1;
    static final long DEFAULT_SLOW_DELAY_MS = 5000;
    static final double DEFAULT_TIMEOUT_RATE = 0.02;

    static FakeSmsConfig defaults() {
        return new FakeSmsConfig(null, null, null, null, null).withDefaults();
    }

    FakeSmsConfig withDefaults() {
        return new FakeSmsConfig(
                failureRate != null ? failureRate : DEFAULT_FAILURE_RATE,
                slowRate != null ? slowRate : DEFAULT_SLOW_RATE,
                slowDelayMs != null ? slowDelayMs : DEFAULT_SLOW_DELAY_MS,
                timeoutRate != null ? timeoutRate : DEFAULT_TIMEOUT_RATE,
                forcedStatus);
    }
}
