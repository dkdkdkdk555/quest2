package com.example.notification.domain;

/** 발송 시도 결과. db_schema.sql의 chk_attempt_result와 같은 값. */
public enum AttemptResult {
    SUCCESS,
    RETRYABLE_ERROR,
    INVALID_REQUEST,
    AUTH_ERROR,
    RESPONSE_TIMEOUT,
    LEASE_EXPIRED
}
