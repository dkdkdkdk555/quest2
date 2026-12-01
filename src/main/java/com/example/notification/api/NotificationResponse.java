package com.example.notification.api;

import com.example.notification.domain.AttemptResult;
import com.example.notification.domain.Channel;
import com.example.notification.domain.NotificationStatus;
import com.example.notification.mapper.AttemptRow;
import com.example.notification.mapper.NotificationRow;
import java.time.OffsetDateTime;
import java.util.List;

/** 조회 응답 (PRD 5.2). */
public record NotificationResponse(
        long id,
        Channel channel,
        String recipient,
        NotificationStatus status,
        int attemptCount,
        OffsetDateTime scheduledAt,
        OffsetDateTime nextAttemptAt,
        OffsetDateTime createdAt,
        List<Attempt> attempts) {

    public record Attempt(
            int attemptNo,
            OffsetDateTime startedAt,
            OffsetDateTime finishedAt,
            AttemptResult result,
            String errorCode) {
    }

    static NotificationResponse of(NotificationRow row, List<AttemptRow> attempts) {
        return new NotificationResponse(
                row.id(), row.channel(), row.recipient(), row.status(), row.attemptCount(),
                row.scheduledAt(), row.nextAttemptAt(), row.createdAt(),
                attempts.stream()
                        .map(a -> new Attempt(a.attemptNo(), a.startedAt(), a.finishedAt(), a.result(), a.errorCode()))
                        .toList());
    }
}
