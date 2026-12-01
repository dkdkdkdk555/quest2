package com.example.notification.api;

/** 오류 응답 코드 (PRD 5장). */
public final class ErrorCode {

    public static final String MISSING_HEADER = "MISSING_HEADER";
    public static final String INVALID_REQUEST = "INVALID_REQUEST";
    public static final String UNSUPPORTED_CHANNEL = "UNSUPPORTED_CHANNEL";
    public static final String NOT_FOUND = "NOT_FOUND";

    private ErrorCode() {
    }
}
