package com.example.notification.cleanup;

import javax.sql.DataSource;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.provider.jdbctemplate.JdbcTemplateLockProvider;
import net.javacrumbs.shedlock.spring.annotation.EnableSchedulerLock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 정리 작업 스케줄과 ShedLock (PRD 3장). 락 테이블은 V1의 shedlock 그대로.
 * 락 시각은 DB 시각을 쓴다 (usingDbTime: 서버 2대의 시계 차이 배제). 기본 최대 유지 25초 (Q2).
 */
@Profile("!fake-vendor")
@ConditionalOnProperty(prefix = "notification.cleanup", name = "enabled", havingValue = "true")
@Configuration
@EnableScheduling
@EnableSchedulerLock(defaultLockAtMostFor = "PT25S")
public class ShedLockConfig {

    @Bean
    public LockProvider lockProvider(DataSource dataSource) {
        return new JdbcTemplateLockProvider(JdbcTemplateLockProvider.Configuration.builder()
                .withJdbcTemplate(new JdbcTemplate(dataSource))
                .usingDbTime()
                .build());
    }
}
