package com.example.notification.intake;

import com.example.notification.domain.NotificationStatus;

/** 접수 결과. duplicate=true면 같은 (client_id, 멱등키)로 이미 접수된 건이다. */
public record AcceptResult(long id, NotificationStatus status, boolean duplicate) {
}
