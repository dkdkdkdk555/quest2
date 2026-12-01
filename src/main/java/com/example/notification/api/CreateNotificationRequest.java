package com.example.notification.api;

import com.example.notification.domain.Channel;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;

/**
 * 접수 요청 본문 (PRD 5.1).
 * channel이 알 수 없는 값이면 역직렬화 단계에서 INVALID_REQUEST, EMAIL·PUSH면 UNSUPPORTED_CHANNEL.
 * scheduledAt은 오프셋이 있어야 한다.
 */
public record CreateNotificationRequest(
        @NotNull Channel channel,
        @NotNull @Size(min = 1, max = 512) String recipient,
        @Size(max = 200) String title,
        @NotNull @Size(min = 1) String body,
        OffsetDateTime scheduledAt) {
}
