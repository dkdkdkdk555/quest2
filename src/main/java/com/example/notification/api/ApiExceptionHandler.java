package com.example.notification.api;

import com.example.notification.intake.UnsupportedChannelException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** 오류를 { "code", "message" }로 응답한다 (PRD 5장). */
@RestControllerAdvice
public class ApiExceptionHandler {

    @ExceptionHandler(ApiException.class)
    ResponseEntity<ErrorResponse> handle(ApiException e) {
        return ResponseEntity.status(e.status()).body(new ErrorResponse(e.code(), e.getMessage()));
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    ResponseEntity<ErrorResponse> handle(MissingRequestHeaderException e) {
        return badRequest(ErrorCode.MISSING_HEADER, e.getHeaderName() + " 헤더가 필요합니다.");
    }

    @ExceptionHandler(UnsupportedChannelException.class)
    ResponseEntity<ErrorResponse> handle(UnsupportedChannelException e) {
        return badRequest(ErrorCode.UNSUPPORTED_CHANNEL, e.getMessage());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ErrorResponse> handle(MethodArgumentNotValidException e) {
        String message = e.getBindingResult().getFieldErrors().stream()
                .map(error -> error.getField() + ": " + error.getDefaultMessage())
                .findFirst()
                .orElse("요청 본문이 올바르지 않습니다.");
        return badRequest(ErrorCode.INVALID_REQUEST, message);
    }

    /** JSON 형식 오류, 알 수 없는 channel 값(Q5), 오프셋 없는 scheduledAt 등. */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ErrorResponse> handle(HttpMessageNotReadableException e) {
        return badRequest(ErrorCode.INVALID_REQUEST, "요청 본문을 읽을 수 없습니다.");
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ErrorResponse> handle(MethodArgumentTypeMismatchException e) {
        return badRequest(ErrorCode.INVALID_REQUEST, e.getName() + " 값이 올바르지 않습니다.");
    }

    private static ResponseEntity<ErrorResponse> badRequest(String code, String message) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(new ErrorResponse(code, message));
    }
}
