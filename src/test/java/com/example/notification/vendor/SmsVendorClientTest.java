package com.example.notification.vendor;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;

import com.example.notification.domain.AttemptResult;
import com.github.tomakehurst.wiremock.http.Fault;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import java.io.IOException;
import java.net.ServerSocket;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

/**
 * 실제 RestClient(JdkClientHttpRequestFactory)의 예외 사슬이 분류기 가정과 맞는지 WireMock으로 확인한다.
 * 실제 연결 타임아웃은 네트워크 환경에 따라 재현이 흔들려 T9 단위 테스트로 고정한다.
 */
class SmsVendorClientTest {

    private static final Duration READ_TIMEOUT = Duration.ofSeconds(1);

    @RegisterExtension
    static WireMockExtension vendor = WireMockExtension.newInstance()
            .options(wireMockConfig().dynamicPort())
            .build();

    private final VendorMessage message = new VendorMessage("01012345678", null, "본문");

    @Test
    void sendsToAndText() {
        vendor.stubFor(post("/fake-sms/send").willReturn(aResponse().withStatus(200).withBody("{\"messageId\":\"m-1\"}")));

        Classification result = client(vendor.baseUrl()).send(message);

        assertThat(result).isEqualTo(new Classification(AttemptResult.SUCCESS, null));
        vendor.verify(postRequestedFor(urlEqualTo("/fake-sms/send"))
                .withRequestBody(equalToJson("{\"to\":\"01012345678\",\"text\":\"본문\"}")));
    }

    @Test
    void errorStatusesAreClassifiedWithoutException() {
        vendor.stubFor(post("/fake-sms/send").willReturn(aResponse().withStatus(503)));
        assertThat(client(vendor.baseUrl()).send(message)).isEqualTo(new Classification(AttemptResult.RETRYABLE_ERROR, "503"));

        vendor.stubFor(post("/fake-sms/send").willReturn(aResponse().withStatus(401)));
        assertThat(client(vendor.baseUrl()).send(message)).isEqualTo(new Classification(AttemptResult.AUTH_ERROR, "401"));

        vendor.stubFor(post("/fake-sms/send").willReturn(aResponse().withStatus(400)));
        assertThat(client(vendor.baseUrl()).send(message)).isEqualTo(new Classification(AttemptResult.INVALID_REQUEST, "400"));

        vendor.stubFor(post("/fake-sms/send").willReturn(aResponse().withStatus(504)));
        assertThat(client(vendor.baseUrl()).send(message)).isEqualTo(new Classification(AttemptResult.RESPONSE_TIMEOUT, "504"));
    }

    @Test
    void slowResponseIsReadTimeout() {
        vendor.stubFor(post("/fake-sms/send").willReturn(aResponse().withStatus(200).withFixedDelay(2000)));

        assertThat(client(vendor.baseUrl()).send(message))
                .isEqualTo(new Classification(AttemptResult.RESPONSE_TIMEOUT, "READ_TIMEOUT"));
    }

    @Test
    void closedPortIsConnectFailed() throws IOException {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }

        assertThat(client("http://localhost:" + closedPort).send(message))
                .isEqualTo(new Classification(AttemptResult.RETRYABLE_ERROR, "CONNECT_FAILED"));
    }

    @Test
    void connectionResetAfterSendIsIoError() {
        vendor.stubFor(post("/fake-sms/send").willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));

        assertThat(client(vendor.baseUrl()).send(message))
                .isEqualTo(new Classification(AttemptResult.RESPONSE_TIMEOUT, "IO_ERROR"));
        // 클라이언트가 POST를 스스로 재시도하지 않는다
        vendor.verify(1, postRequestedFor(urlEqualTo("/fake-sms/send")));
    }

    private static SmsVendorClient client(String baseUrl) {
        return new SmsVendorClient(new SmsVendorProperties(baseUrl, Duration.ofSeconds(2), READ_TIMEOUT));
    }
}
