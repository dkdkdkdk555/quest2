package com.example.notification.mapper;

import com.example.notification.domain.NotificationStatus;

/** 멱등키 충돌 시 기존 알림의 id와 현재 상태. */
public record IdAndStatus(long id, NotificationStatus status) {
}
