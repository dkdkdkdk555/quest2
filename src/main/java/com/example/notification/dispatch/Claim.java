package com.example.notification.dispatch;

/** ②-b 결과. attemptCount는 +1된 시도 횟수, attemptNo는 이번 시도의 이력 순번. */
public record Claim(int attemptCount, int attemptNo) {
}
