package com.example.notification.vendor;

import static com.example.notification.domain.AttemptResult.RESPONSE_TIMEOUT;
import static com.example.notification.domain.AttemptResult.RETRYABLE_ERROR;
import static org.assertj.core.api.Assertions.assertThat;

import com.example.notification.domain.AttemptResult;
import java.io.IOException;
import java.net.ConnectException;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.web.client.ResourceAccessException;

/** T9 응답 분류 단위 테스트 (PRD 6.4 표의 모든 행). */
class ResponseClassifierTest {

    @ParameterizedTest(name = "HTTP {0} → {1} / {2}")
    @CsvSource(nullValues = "null", value = {
            "200, SUCCESS,          null",
            "201, SUCCESS,          null",
            "204, SUCCESS,          null",
            "500, RETRYABLE_ERROR,  500",
            "502, RETRYABLE_ERROR,  502",
            "503, RETRYABLE_ERROR,  503",
            "429, RETRYABLE_ERROR,  429",
            "408, RETRYABLE_ERROR,  408",
            "501, RETRYABLE_ERROR,  501",   // 504 외 5xx (Q4)
            "505, RETRYABLE_ERROR,  505",
            "400, INVALID_REQUEST,  400",
            "404, INVALID_REQUEST,  404",
            "422, INVALID_REQUEST,  422",
            "409, INVALID_REQUEST,  409",   // 그 밖의 4xx
            "401, AUTH_ERROR,       401",
            "403, AUTH_ERROR,       403",
            "504, RESPONSE_TIMEOUT, 504",
    })
    void classifiesHttpStatus(int status, AttemptResult result, String errorCode) {
        assertThat(ResponseClassifier.classify(status)).isEqualTo(new Classification(result, errorCode));
    }

    @Test
    void connectTimeoutIsRetryable() {
        // JDK가 실제로 만드는 모양: HttpConnectTimeoutException(cause = ConnectException)
        HttpConnectTimeoutException connectTimeout = new HttpConnectTimeoutException("HTTP connect timed out");
        connectTimeout.initCause(new ConnectException("HTTP connect timed out"));

        assertThat(ResponseClassifier.classify(wrap(connectTimeout)))
                .isEqualTo(new Classification(RETRYABLE_ERROR, "CONNECT_TIMEOUT"));
    }

    @Test
    void connectTimeoutIsNotClassifiedAsReadTimeout() {
        // HttpConnectTimeoutException은 HttpTimeoutException의 하위 클래스다. 판정 순서가 바뀌면 이 테스트가 깨진다
        assertThat(new HttpConnectTimeoutException("x")).isInstanceOf(HttpTimeoutException.class);
        assertThat(ResponseClassifier.classify(wrap(new HttpConnectTimeoutException("x"))).errorCode())
                .isEqualTo("CONNECT_TIMEOUT");
    }

    @Test
    void connectionRefusedIsRetryable() {
        assertThat(ResponseClassifier.classify(wrap(new ConnectException("Connection refused"))))
                .isEqualTo(new Classification(RETRYABLE_ERROR, "CONNECT_FAILED"));
    }

    @Test
    void readTimeoutIsResponseTimeout() {
        assertThat(ResponseClassifier.classify(wrap(new HttpTimeoutException("request timed out"))))
                .isEqualTo(new Classification(RESPONSE_TIMEOUT, "READ_TIMEOUT"));
    }

    @Test
    void disconnectAfterSendIsResponseTimeout() {
        assertThat(ResponseClassifier.classify(wrap(new IOException("Connection reset"))))
                .isEqualTo(new Classification(RESPONSE_TIMEOUT, "IO_ERROR"));
    }

    @Test
    void deeplyWrappedCauseIsFound() {
        Throwable nested = new RuntimeException(new IllegalStateException(new HttpTimeoutException("timed out")));

        assertThat(ResponseClassifier.classify(wrap(nested)).errorCode()).isEqualTo("READ_TIMEOUT");
    }

    @Test
    void unknownErrorIsResponseTimeout() {
        assertThat(ResponseClassifier.classify(new IllegalStateException("?")))
                .isEqualTo(new Classification(RESPONSE_TIMEOUT, "IO_ERROR"));
    }

    private static ResourceAccessException wrap(Throwable cause) {
        IOException io = cause instanceof IOException e ? e : new IOException(cause);
        return new ResourceAccessException("I/O error on POST request", io);
    }
}
