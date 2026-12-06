package com.stock.dashboard.dao;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.util.TimeZone;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * 운영과 같은 조건(앱 JVM 은 Asia/Seoul, MySQL 은 UTC)에서 DB 가 NOW() 로 기록한 시각을 앱이 제대로 읽는지 확인한다.
 * serverTimezone=Asia/Seoul 이면 "15분 뒤"를 "8시간 45분 전"으로 읽어 계정 잠금(LOCKED_UNTIL)이 바로 풀렸다.
 */
@EnabledIfEnvironmentVariable(named = "RUN_INTEGRATION_TESTS", matches = "true",
        disabledReason = "Testcontainers 통합 테스트는 CI(Ubuntu) 또는 RUN_INTEGRATION_TESTS=true 환경에서만 실행")
@DisplayName("DB 시간대: 앱(Asia/Seoul)·DB(UTC)")
class DbTimeZoneIntegrationTest {

    private static Timestamp fifteenMinutesLater(String serverTimezone) {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:tc:mysql:8.0.36:///tz_test?TC_DAEMON=true&serverTimezone=" + serverTimezone, "test", "test");
        ds.setDriverClassName("org.testcontainers.jdbc.ContainerDatabaseDriver");
        return new JdbcTemplate(ds).queryForObject("SELECT DATE_ADD(NOW(), INTERVAL 15 MINUTE)", Timestamp.class);
    }

    @Test
    @DisplayName("serverTimezone=UTC 면 DB 의 NOW()+15분이 앱에서도 15분 뒤다")
    void dbNowReadsAsSameInstant() {
        TimeZone original = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Seoul"));
        try {
            long diff = fifteenMinutesLater("UTC").getTime() - System.currentTimeMillis();
            assertThat(diff).isBetween(14 * 60_000L, 16 * 60_000L);
            // 예전 설정은 9시간 어긋났다(회귀 확인용)
            long oldDiff = fifteenMinutesLater("Asia/Seoul").getTime() - System.currentTimeMillis();
            assertThat(oldDiff).isNegative();
        } finally {
            TimeZone.setDefault(original);
        }
    }
}
