package com.example.notification.domain;

/** 알림 상태. 조회 응답용이며, SQL에서는 상태 값을 리터럴로 쓴다 (부분 인덱스). */
public enum NotificationStatus {
    PENDING, PROCESSING, SENT, FAILED, UNKNOWN
}
