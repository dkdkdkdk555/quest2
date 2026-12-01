package com.example.notification.vendor;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** SMS 업체 연결 설정. 연결 2초, 응답 20초 (PRD 3장·6.1). */
@ConfigurationProperties("notification.vendor.sms")
public record SmsVendorProperties(String baseUrl, Duration connectTimeout, Duration readTimeout) {
}
