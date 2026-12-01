package com.example.notification.mapper;

import com.example.notification.domain.Channel;
import com.example.notification.domain.NotificationStatus;
import java.time.OffsetDateTime;

/** 조회용 알림 행. SELECT 컬럼 순서와 생성자 인자 순서가 같아야 한다. */
public record NotificationRow(
        long id,
        Channel channel,
        String recipient,
        NotificationStatus status,
        int attemptCount,
        OffsetDateTime scheduledAt,
        OffsetDateTime nextAttemptAt,
        OffsetDateTime createdAt) {
}
