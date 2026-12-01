package com.example.notification.api;

import org.springframework.http.HttpStatus;

/** 오류 코드와 HTTP 상태를 담은 API 예외. {@link ApiExceptionHandler}가 { code, message }로 바꾼다. */
public class ApiException extends RuntimeException {

    private final HttpStatus status;
    private final String code;

    public ApiException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public static ApiException invalidRequest(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_REQUEST, message);
    }

    public static ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, ErrorCode.NOT_FOUND, "알림을 찾을 수 없습니다.");
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }
}
