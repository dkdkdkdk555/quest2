package com.example.notification.dispatch;

import com.example.notification.domain.NotificationStatus;

/** 결과 기록 후 알림의 다음 상태. retryDelaySeconds가 null이면 next_attempt_at을 그대로 둔다. */
public record Decision(NotificationStatus nextStatus, Integer retryDelaySeconds) {
}
