package com.stock.dashboard.dao;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import com.stock.dashboard.security.TokenHasher;

/**
 * DB 리팩토링(V7~V11)이 운영처럼 데이터가 든 V6 구조를 제대로 옮기는지 확인한다.
 * 빈 DB 에 V1~V11 을 적용하는 것은 다른 통합 테스트가 이미 한다. 여기서는 V6 까지 적용 → 예전 형태의 행 입력 → 끝까지 적용.
 */
@EnabledIfEnvironmentVariable(named = "RUN_INTEGRATION_TESTS", matches = "true",
        disabledReason = "Testcontainers 통합 테스트는 CI(Ubuntu) 또는 RUN_INTEGRATION_TESTS=true 환경에서만 실행")
@DisplayName("[DB 리팩토링] V6 데이터 → V11 이전")
class MigrationDataIntegrationTest {

    private static DriverManagerDataSource dataSource(String db) {
        // TC_DAEMON: 연결을 닫아도 컨테이너를 유지한다(DriverManagerDataSource 는 호출마다 연결을 새로 연다).
        DriverManagerDataSource ds = new DriverManagerDataSource("jdbc:tc:mysql:8.0.36:///" + db + "?TC_DAEMON=true", "test", "test");
        ds.setDriverClassName("org.testcontainers.jdbc.ContainerDatabaseDriver");
        return ds;
    }

    private static Flyway flyway(DriverManagerDataSource ds, String target) {
        return Flyway.configure().dataSource(ds).locations("classpath:db/migration").target(target).load();
    }

    @Test
    @DisplayName("예전 형태의 행이 ITEM_ID·USER_ID·DATE·해시 토큰으로 옮겨진다")
    void migratesLegacyRows() {
        DriverManagerDataSource ds = dataSource("migration_ok");
        flyway(ds, "6").migrate();
        JdbcTemplate jdbc = new JdbcTemplate(ds);

        jdbc.update("INSERT INTO USERS (EMAIL, PASSWORD, NICKNAME, EMAIL_VERIFIED, EMAIL_VERIFY_TOKEN, PASSWORD_RESET_TOKEN, PASSWORD_RESET_EXPIRY, profile_image_url) "
                + "VALUES ('a@test.com', 'x', '개미', 'N', 'verify-raw', 'reset-raw', NOW() + INTERVAL 1 HOUR, 'https://img')");
        jdbc.update("INSERT INTO USERS (EMAIL, PASSWORD, NICKNAME, EMAIL_VERIFIED, ROLE) VALUES ('admin', 'x', '관리자', 'Y', 'ADMIN')");
        long userId  = jdbc.queryForObject("SELECT USER_ID FROM USERS WHERE EMAIL = 'a@test.com'", Long.class);
        long adminId = jdbc.queryForObject("SELECT USER_ID FROM USERS WHERE EMAIL = 'admin'", Long.class);
        jdbc.update("INSERT INTO STOCK_ITEM (TICKER, ITEM_NM, MARKET) VALUES ('005930', '삼성전자', 'KOSPI')");
        long itemId = jdbc.queryForObject("SELECT ITEM_ID FROM STOCK_ITEM WHERE TICKER = '005930'", Long.class);

        jdbc.update("INSERT INTO portfolio (user_id, ticker, stock_name, quantity, buy_price, buy_date) VALUES (?, '005930', '아무이름', 2.5, 70000, '20260102')", userId);
        jdbc.update("INSERT INTO PRICE_ALERT (USER_ID, ITEM_ID, TICKER, STOCK_NAME, TARGET_PRICE, ALERT_TYPE) VALUES (?, NULL, '005930', '삼성', 80000, 'ABOVE')", userId);
        jdbc.update("INSERT INTO CHAT_MESSAGE (TICKER, USER_EMAIL, NICKNAME, CONTENT, CREATED_AT) VALUES ('005930', 'a@test.com', '옛닉', '안녕', '2026-01-01 00:00:00')");
        jdbc.update("INSERT INTO CHAT_MESSAGE (TICKER, USER_EMAIL, NICKNAME, CONTENT, CREATED_AT) VALUES ('005930', NULL, '탈퇴한 회원', '예전 글', '2026-01-01 00:00:01')");
        jdbc.update("INSERT INTO CERTIFICATION_USE (IMP_UID, USER_EMAIL, PURPOSE) VALUES ('imp_1', 'a@test.com', 'SIGNUP')");
        jdbc.update("INSERT INTO CERTIFICATION_USE (IMP_UID, USER_EMAIL, PURPOSE) VALUES ('imp_2', NULL, 'VERIFY')");
        jdbc.update("INSERT INTO NOTICE (TITLE, CONTENT, CREATED_BY) VALUES ('점검', '내용', 'admin')");
        jdbc.update("INSERT INTO USER_SOCIAL (user_id, provider, provider_email) VALUES (?, 'KAKAO', 'k@kakao.com')", userId);

        flyway(ds, "latest").migrate();

        // 포트폴리오: ITEM_ID 로 연결, 매수일 DATE, 예전 종목명 컬럼은 사라짐
        assertThat(jdbc.queryForObject("SELECT ITEM_ID FROM PORTFOLIO WHERE USER_ID = ?", Long.class, userId)).isEqualTo(itemId);
        assertThat(jdbc.queryForObject("SELECT DATE_FORMAT(BUY_DATE, '%Y%m%d') FROM PORTFOLIO", String.class)).isEqualTo("20260102");
        assertThat(columnCount(jdbc, "PORTFOLIO", "STOCK_NAME")).isZero();
        // 가격 알림: 비어 있던 ITEM_ID 를 티커로 채움
        assertThat(jdbc.queryForObject("SELECT ITEM_ID FROM PRICE_ALERT", Long.class)).isEqualTo(itemId);
        // 채팅: 보낸 사람은 USER_ID, 익명화된 글은 NULL. 컨테이너 시간대는 UTC 라 시각은 그대로.
        assertThat(jdbc.queryForObject("SELECT USER_ID FROM CHAT_MESSAGE WHERE CONTENT = '안녕'", Long.class)).isEqualTo(userId);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM CHAT_MESSAGE WHERE CONTENT = '예전 글' AND USER_ID IS NULL", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT DATE_FORMAT(CREATED_AT, '%Y-%m-%d %H:%i:%s') FROM CHAT_MESSAGE WHERE CONTENT = '안녕'", String.class))
                .isEqualTo("2026-01-01 00:00:00");
        // 본인인증 기록·공지 작성자
        assertThat(jdbc.queryForObject("SELECT USER_ID FROM CERTIFICATION_USE WHERE IMP_UID = 'imp_1'", Long.class)).isEqualTo(userId);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM CERTIFICATION_USE WHERE IMP_UID = 'imp_2' AND USER_ID IS NULL", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT CREATED_BY FROM NOTICE", Long.class)).isEqualTo(adminId);
        // 토큰: 원문 대신 해시로 옮겨져 이미 보낸 링크도 그대로 쓰인다
        assertThat(jdbc.queryForObject("SELECT TOKEN_HASH FROM USER_TOKEN WHERE USER_ID = ? AND TOKEN_TYPE = 'EMAIL_VERIFY'", String.class, userId))
                .isEqualTo(TokenHasher.sha256Hex("verify-raw"));
        assertThat(jdbc.queryForObject("SELECT TOKEN_HASH FROM USER_TOKEN WHERE USER_ID = ? AND TOKEN_TYPE = 'PASSWORD_RESET'", String.class, userId))
                .isEqualTo(TokenHasher.sha256Hex("reset-raw"));
        assertThat(columnCount(jdbc, "USERS", "EMAIL_VERIFY_TOKEN")).isZero();
        assertThat(jdbc.queryForObject("SELECT PROFILE_IMAGE_URL FROM USERS WHERE USER_ID = ?", String.class, userId)).isEqualTo("https://img");
        // 제약: CHECK 가 잘못된 값을 막는다
        assertThatThrownBy(() -> jdbc.update("UPDATE USERS SET ROLE = 'ROOT' WHERE USER_ID = ?", userId))
                .hasMessageContaining("CK_USERS_ROLE");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() "
                + "AND TABLE_NAME = 'STOCK_PRICE' AND INDEX_NAME = 'UK_STOCK_PRICE_ITEM_DATE'", Integer.class)).isPositive();
    }

    @Test
    @DisplayName("[안전장치] 짝이 없는 행이 있으면 V7 이 아무것도 바꾸기 전에 멈춘다")
    void guardStopsBeforeChanges() {
        DriverManagerDataSource ds = dataSource("migration_guard");
        flyway(ds, "6").migrate();
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        jdbc.update("INSERT INTO USERS (EMAIL, PASSWORD) VALUES ('b@test.com', 'x')");
        long userId = jdbc.queryForObject("SELECT USER_ID FROM USERS WHERE EMAIL = 'b@test.com'", Long.class);
        jdbc.update("INSERT INTO portfolio (user_id, ticker, stock_name, quantity, buy_price, buy_date) VALUES (?, 'AAPL', '애플', 1, 100, '20260102')", userId);

        assertThatThrownBy(() -> flyway(ds, "latest").migrate()).hasStackTraceContaining("CK_GUARD_PORTFOLIO_TICKER_MISSING");
        // 소문자 portfolio 가 그대로 있다 = 이름 변경 전에 멈췄다
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA = DATABASE() "
                + "AND BINARY TABLE_NAME = 'portfolio'", Integer.class)).isEqualTo(1);
    }

    private static int columnCount(JdbcTemplate jdbc, String table, String column) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() "
                + "AND TABLE_NAME = ? AND COLUMN_NAME = ?", Integer.class, table, column);
    }
}
