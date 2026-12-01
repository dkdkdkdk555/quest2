package com.example.notification.mapper;

import com.example.notification.domain.Channel;
import java.time.OffsetDateTime;

/** 접수 INSERT 파라미터. */
public record NewNotification(
        String clientId,
        String idempotencyKey,
        Channel channel,
        String recipient,
        String title,
        String body,
        OffsetDateTime scheduledAt) {
}
