package com.stock.dashboard.dao;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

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
    @DisplayName("운영과 같은 V6 DB(자동 인덱스 없음·시세 중복)에서 수동 스크립트 → V7~V11 이 데이터를 제대로 옮긴다")
    void migratesLegacyRows() throws Exception {
        DriverManagerDataSource ds = dataSource("migration_ok");
        flyway(ds, "6").migrate();
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        // 운영(2026-12-01 진단)에는 FK 용 자동 인덱스가 없다. V2 인덱스가 생길 때 MySQL 이 지웠다. 빈 DB 에만 있는 것을 같게 맞춘다.
        for (String sql : new String[] {
                "ALTER TABLE USER_WATCHLIST DROP INDEX USER_ID", "ALTER TABLE USER_WATCHLIST DROP INDEX ITEM_ID",
                "ALTER TABLE PRICE_ALERT DROP INDEX USER_ID", "ALTER TABLE portfolio DROP INDEX fk_portfolio_user",
                "ALTER TABLE STOCK_PRICE DROP INDEX ITEM_ID" }) {
            jdbc.execute(sql);
        }

        jdbc.update("INSERT INTO USERS (EMAIL, PASSWORD, NICKNAME, EMAIL_VERIFIED, EMAIL_VERIFY_TOKEN, PASSWORD_RESET_TOKEN, PASSWORD_RESET_EXPIRY, profile_image_url, ADDRESS, ADDRESS_DETAIL) "
                + "VALUES ('a@test.com', 'x', '개미', 'N', 'verify-raw', 'reset-raw', NOW() + INTERVAL 1 HOUR, 'https://img', '서울', '101호')");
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
        jdbc.update("INSERT INTO USER_SOCIAL (user_id, provider, provider_email) VALUES (?, 'GOOGLE', 'google_555@google.com')", userId);
        jdbc.update("INSERT INTO USER_SOCIAL (user_id, provider, provider_email) VALUES (?, 'KAKAO', 'kakao_98765@kakao.com')", adminId);
        jdbc.update("INSERT INTO USER_WATCHLIST (USER_ID, ITEM_ID) VALUES (?, ?)", userId, itemId);
        // 시세 중복 2건 + 거래일 없는 행 1건: 수동 스크립트가 1건만 남겨야 한다
        jdbc.update("INSERT INTO STOCK_PRICE (ITEM_ID, CLOSE_PRICE, TRADE_DATE) VALUES (?, 100, '2026-01-02'), (?, 101, '2026-01-02'), (?, 102, NULL)",
                itemId, itemId, itemId);

        // 운영 순서 그대로: 수동 스크립트(시세 정리) → 배포(Flyway V7~V11)
        try (Connection conn = ds.getConnection()) {
            ScriptUtils.executeSqlScript(conn, new FileSystemResource("sql/V20261201_stock_price_refactor.sql"));
        }
        flyway(ds, "latest").migrate();

        // 시세: 먼저 넣은 행만 남고 거래일 없는 행은 지워졌다. 유니크 키로 같은 날 두 번 넣을 수 없다.
        assertThat(jdbc.queryForObject("SELECT CLOSE_PRICE FROM STOCK_PRICE WHERE ITEM_ID = ?", Long.class, itemId)).isEqualTo(100L);
        assertThatThrownBy(() -> jdbc.update("INSERT INTO STOCK_PRICE (ITEM_ID, CLOSE_PRICE, TRADE_DATE) VALUES (?, 1, '2026-01-02')", itemId))
                .hasMessageContaining("UK_STOCK_PRICE_ITEM_DATE");
        // 관심종목 FK 가 CASCADE 로 다시 걸렸다
        assertThat(jdbc.queryForObject("SELECT DELETE_RULE FROM information_schema.REFERENTIAL_CONSTRAINTS WHERE CONSTRAINT_SCHEMA = DATABASE() "
                + "AND CONSTRAINT_NAME = 'FK_USER_WATCHLIST_USER'", String.class)).isEqualTo("CASCADE");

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
        // V12: 대체 주소로 연동된 행은 주소에서 소셜 회원번호를 채우고, 실제 주소 행은 다음 로그인 때 채우도록 비워 둔다
        assertThat(jdbc.queryForObject("SELECT PROVIDER_USER_ID FROM USER_SOCIAL WHERE PROVIDER = 'KAKAO' AND USER_ID = ?", String.class, adminId)).isEqualTo("98765");
        assertThat(jdbc.queryForObject("SELECT PROVIDER_USER_ID FROM USER_SOCIAL WHERE PROVIDER = 'GOOGLE' AND USER_ID = ?", String.class, userId)).isEqualTo("555");
        assertThat(jdbc.queryForObject("SELECT PROVIDER_USER_ID FROM USER_SOCIAL WHERE PROVIDER = 'KAKAO' AND USER_ID = ?", String.class, userId)).isNull();
        assertThat(jdbc.queryForObject("SELECT PROFILE_IMAGE_URL FROM USERS WHERE USER_ID = ?", String.class, userId)).isEqualTo("https://img");
        // V15: 더 이상 받지 않는 주소는 비운다
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM USERS WHERE ADDRESS IS NOT NULL OR ADDRESS_DETAIL IS NOT NULL", Integer.class)).isZero();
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
