package com.example.notification.dispatch;

import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;

import com.example.notification.AbstractIntegrationTest;
import com.example.notification.domain.Channel;
import com.example.notification.intake.IntakeService;
import com.example.notification.mapper.NewNotification;
import com.example.notification.vendor.VendorClient;
import com.github.tomakehurst.wiremock.WireMockServer;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 발송 통합 테스트 베이스.
 * 업체는 WireMock으로 응답 순서를 통제하고, 디스패처는 테스트가 직접 시작·중지한다.
 */
@SpringBootTest
abstract class AbstractDispatchTest extends AbstractIntegrationTest {

    static final String SEND_PATH = "/fake-sms/send";

    static final WireMockServer VENDOR = new WireMockServer(wireMockConfig().dynamicPort().containerThreads(60));

    static {
        VENDOR.start();
    }

    @DynamicPropertySource
    static void vendorUrl(DynamicPropertyRegistry registry) {
        registry.add("notification.vendor.sms.base-url", VENDOR::baseUrl);
    }

    @Autowired
    protected ChannelDispatcherFactory dispatcherFactory;

    @Autowired
    protected VendorClient smsVendorClient;

    @Autowired
    protected IntakeService intakeService;

    private final List<ChannelDispatcher> started = new ArrayList<>();

    @BeforeEach
    void resetState() {
        truncateTables();
        VENDOR.resetAll();
    }

    @AfterEach
    void stopDispatchers() {
        started.forEach(ChannelDispatcher::stop);
        started.clear();
    }

    protected ChannelDispatcher startDispatcher(String serverId) {
        ChannelDispatcher dispatcher = dispatcherFactory.create(serverId, smsVendorClient);
        started.add(dispatcher);
        dispatcher.start();
        return dispatcher;
    }

    protected long accept(String recipient) {
        return accept(recipient, null);
    }

    protected long accept(String recipient, OffsetDateTime scheduledAt) {
        return intakeService.accept(new NewNotification(
                "test-client", UUID.randomUUID().toString(), Channel.SMS, recipient, null, "본문", scheduledAt)).id();
    }

    protected String status(long id) {
        return jdbcTemplate.queryForObject("SELECT status FROM notification WHERE id = ?", String.class, id);
    }

    protected int attemptCount(long id) {
        return jdbcTemplate.queryForObject("SELECT attempt_count FROM notification WHERE id = ?", Integer.class, id);
    }

    /** 시도 이력을 "attempt_no:result:error_code" 형태로. */
    protected List<String> attempts(long id) {
        return jdbcTemplate.queryForList(
                "SELECT attempt_no || ':' || result || ':' || COALESCE(error_code, '-') FROM notification_attempt"
                        + " WHERE notification_id = ? ORDER BY attempt_no", String.class, id);
    }

    protected int vendorRequests() {
        return VENDOR.findAll(postRequestedFor(urlEqualTo(SEND_PATH))).size();
    }
}
