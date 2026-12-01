package com.example.notification.vendor;

import static com.example.notification.domain.AttemptResult.AUTH_ERROR;
import static com.example.notification.domain.AttemptResult.INVALID_REQUEST;
import static com.example.notification.domain.AttemptResult.RESPONSE_TIMEOUT;
import static com.example.notification.domain.AttemptResult.RETRYABLE_ERROR;
import static com.example.notification.domain.AttemptResult.SUCCESS;

import java.net.ConnectException;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.function.Predicate;

/**
 * 업체 응답 분류 (PRD 6.4).
 *
 * <pre>
 * 2xx                          SUCCESS
 * 500·502·503 등 504 외 5xx, 429, 408   RETRYABLE_ERROR  (HTTP 코드)
 * 연결 타임아웃 / 연결 거부        RETRYABLE_ERROR  CONNECT_TIMEOUT / CONNECT_FAILED
 * 401·403                      AUTH_ERROR       (HTTP 코드)
 * 그 밖의 4xx                   INVALID_REQUEST  (HTTP 코드)
 * 응답 타임아웃 / 504 / 전송 후 끊김  RESPONSE_TIMEOUT READ_TIMEOUT / 504 / IO_ERROR
 * 판정 불가                      RESPONSE_TIMEOUT IO_ERROR  (중복 발송보다 확인 요청이 낫다)
 * </pre>
 */
public final class ResponseClassifier {

    public static final String CONNECT_TIMEOUT = "CONNECT_TIMEOUT";
    public static final String CONNECT_FAILED = "CONNECT_FAILED";
    public static final String READ_TIMEOUT = "READ_TIMEOUT";
    public static final String IO_ERROR = "IO_ERROR";

    private ResponseClassifier() {
    }

    public static Classification classify(int httpStatus) {
        String code = String.valueOf(httpStatus);
        if (httpStatus >= 200 && httpStatus < 300) {
            return Classification.of(SUCCESS, null);
        }
        if (httpStatus == 504) {
            return Classification.of(RESPONSE_TIMEOUT, code);
        }
        if (httpStatus >= 500 && httpStatus < 600) {
            return Classification.of(RETRYABLE_ERROR, code);   // 504 외 5xx (Q4)
        }
        if (httpStatus == 429 || httpStatus == 408) {
            return Classification.of(RETRYABLE_ERROR, code);
        }
        if (httpStatus == 401 || httpStatus == 403) {
            return Classification.of(AUTH_ERROR, code);
        }
        if (httpStatus >= 400 && httpStatus < 500) {
            return Classification.of(INVALID_REQUEST, code);
        }
        // 1xx·3xx는 따로 다루지 않는다 (Q4). 판정 불가로 보고 보수적으로 UNKNOWN 쪽
        return Classification.of(RESPONSE_TIMEOUT, code);
    }

    /**
     * 예외 분류. RestClient는 연결·응답 타임아웃을 모두 ResourceAccessException으로 감싸므로
     * 원인 사슬 전체에서 우선순위대로 찾는다.
     * HttpConnectTimeoutException은 HttpTimeoutException의 하위 클래스이고, JDK는 그 원인으로
     * ConnectException을 붙이므로 연결 타임아웃을 가장 먼저 본다.
     */
    public static Classification classify(Throwable error) {
        if (hasCause(error, HttpConnectTimeoutException.class::isInstance)) {
            return Classification.of(RETRYABLE_ERROR, CONNECT_TIMEOUT);
        }
        if (hasCause(error, ConnectException.class::isInstance)) {
            return Classification.of(RETRYABLE_ERROR, CONNECT_FAILED);
        }
        if (hasCause(error, HttpTimeoutException.class::isInstance)) {
            return Classification.of(RESPONSE_TIMEOUT, READ_TIMEOUT);
        }
        // 요청을 보낸 뒤 연결이 끊긴 경우(IOException)와 판정 불가 예외 모두 IO_ERROR (Q4)
        return Classification.of(RESPONSE_TIMEOUT, IO_ERROR);
    }

    private static boolean hasCause(Throwable error, Predicate<Throwable> matcher) {
        for (Throwable t = error; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (matcher.test(t)) {
                return true;
            }
        }
        return false;
    }
}
