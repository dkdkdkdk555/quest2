package com.example.notification;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

/** Flyway V1(= db_schema.sql)이 적용되어 테이블·부분 인덱스가 만들어졌는지 확인한다. */
@SpringBootTest
class SchemaMigrationTest extends AbstractIntegrationTest {

    @Test
    void v1MigrationApplied() {
        List<String> versions = jdbcTemplate.queryForList(
                "SELECT version FROM flyway_schema_history WHERE success", String.class);

        assertThat(versions).containsExactly("1");
    }

    @Test
    void allTablesExist() {
        List<String> tables = jdbcTemplate.queryForList(
                "SELECT table_name FROM information_schema.tables WHERE table_schema = 'public'", String.class);

        assertThat(tables).contains("notification", "notification_attempt", "channel_control", "shedlock");
    }

    @Test
    void partialIndexesExist() {
        List<String> indexes = jdbcTemplate.queryForList(
                "SELECT indexname FROM pg_indexes WHERE schemaname = 'public' AND tablename = 'notification'",
                String.class);

        assertThat(indexes).contains("ix_notification_pending", "ix_notification_processing", "ix_notification_unknown");
    }
}
