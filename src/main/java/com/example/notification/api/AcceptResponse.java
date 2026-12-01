package com.example.notification.api;

import com.example.notification.domain.NotificationStatus;

public record AcceptResponse(long id, NotificationStatus status, boolean duplicate) {
}
