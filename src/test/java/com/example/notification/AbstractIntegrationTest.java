package com.example.notification;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * 통합 테스트 베이스.
 * PostgreSQL 16 컨테이너 하나를 모든 테스트 클래스가 공유하고, 스키마는 Flyway(V1)로 만든다.
 * 하위 클래스가 {@code @SpringBootTest}를 붙인다.
 * test 프로필: 자동 디스패처·정리 작업을 끄고 시간 값을 짧게 둔다 (application-test.yml).
 */
@ActiveProfiles("test")
public abstract class AbstractIntegrationTest {

    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16");

    static {
        POSTGRES.start();
    }

    @Autowired
    protected JdbcTemplate jdbcTemplate;

    /** 업무 테이블을 비운다. 테스트끼리 데이터가 섞이지 않게 각 테스트 앞에서 부른다. */
    protected void truncateTables() {
        jdbcTemplate.execute("TRUNCATE notification_attempt, notification, channel_control RESTART IDENTITY");
    }
}
