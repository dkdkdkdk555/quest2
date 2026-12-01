package com.example.notification.mapper;

import java.util.UUID;

/** ① 집기로 집힌 알림. SELECT(RETURNING) 컬럼 순서와 생성자 인자 순서가 같아야 한다. */
public record PickedNotification(long id, UUID lockToken, String recipient, String title, String body) {
}
