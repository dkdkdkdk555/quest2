package com.example.notification.vendor;

import com.example.notification.domain.Channel;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * SMS 업체 클라이언트 (PRD 3장, 7.1).
 * RestClient + JdkClientHttpRequestFactory. 연결 타임아웃은 HttpClient에, 응답 타임아웃은 요청 팩토리에 건다.
 */
@Component
public class SmsVendorClient implements VendorClient {

    private static final Logger log = LoggerFactory.getLogger(SmsVendorClient.class);

    private final RestClient restClient;
    private final Duration responseTimeout;

    public SmsVendorClient(SmsVendorProperties properties) {
        this.responseTimeout = properties.readTimeout();
        HttpClient httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(properties.connectTimeout())
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(properties.readTimeout());

        this.restClient = RestClient.builder()
                .baseUrl(properties.baseUrl())
                .requestFactory(requestFactory)
                .build();
    }

    @Override
    public Channel channel() {
        return Channel.SMS;
    }

    @Override
    public Duration responseTimeout() {
        return responseTimeout;
    }

    @Override
    public Classification send(VendorMessage message) {
        try {
            // 4xx·5xx에서도 예외를 던지지 않고 상태 코드만 받는다. 응답 본문(messageId)은 저장하지 않는다
            int status = restClient.post()
                    .uri("/fake-sms/send")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("to", message.recipient(), "text", message.body()))
                    .exchange((request, response) -> response.getStatusCode().value());
            return ResponseClassifier.classify(status);
        } catch (RuntimeException e) {
            log.debug("SMS 업체 호출 예외: {}", e.toString());
            return ResponseClassifier.classify(e);
        }
    }
}
