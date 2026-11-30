package com.stock.dashboard.dao;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.apache.ibatis.session.SqlSession;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.stock.dashboard.dto.UserDto;

@Testcontainers
@MybatisTest
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@EnabledIfEnvironmentVariable(
        named = "RUN_INTEGRATION_TESTS",
        matches = "true",
        disabledReason = "Testcontainers 통합 테스트는 CI(Ubuntu) 또는 RUN_INTEGRATION_TESTS=true 환경에서만 실행")
@DisplayName("UserDao 통합 테스트 — Testcontainers (MySQL 8)")
class UserDaoIntegrationTest {

    @Autowired
    private UserDao userDao;

    private UserDto newUser(String email, String nickname) {
        UserDto dto = new UserDto();
        dto.setEmail(email);
        dto.setPassword("encoded-password");
        dto.setName("홍길동");
        dto.setNickname(nickname);
        dto.setPhone("01012345678");
        dto.setAddress("서울");
        dto.setAddressDetail("101호");
        dto.setEmailVerifyToken(UUID.randomUUID().toString());
        return dto;
    }

    @BeforeEach
    void cleanDb() {
        // MybatisTest 는 기본적으로 각 테스트 후 롤백. 추가 정리 불필요.
    }

    @Test
    @DisplayName("insertUser 후 findByEmail 로 다시 조회할 수 있다")
    void insertAndFindByEmail() {
        String email = "alice-" + UUID.randomUUID() + "@test.com";
        userDao.insertUser(newUser(email, "alice" + System.nanoTime() % 10000));

        UserDto loaded = userDao.findByEmail(email);

        assertThat(loaded).isNotNull();
        assertThat(loaded.getEmail()).isEqualTo(email);
        assertThat(loaded.getEmailVerified()).isEqualTo("N");
        assertThat(loaded.getAccountLocked()).isEqualTo("N");
    }

    @Test
    @DisplayName("checkEmailExists 는 활성 계정만 카운트한다 (softDelete 계정 제외)")
    void checkEmailExists_excludesSoftDeleted() {
        String email = "bob-" + UUID.randomUUID() + "@test.com";
        userDao.insertUser(newUser(email, "bob" + System.nanoTime() % 10000));

        assertThat(userDao.checkEmailExists(email)).isEqualTo(1);

        UserDto user = userDao.findByEmail(email);
        userDao.softDeleteUser(user.getUserId(), "테스트 탈퇴");

        assertThat(userDao.checkEmailExists(email)).isEqualTo(0);
        assertThat(userDao.findByEmail(email)).isNull();
    }

    @Test
    @DisplayName("softDelete → findByEmailIncludeDeleted → restore 전체 플로우")
    void softDelete_includeDeleted_restore() {
        String email = "carol-" + UUID.randomUUID() + "@test.com";
        userDao.insertUser(newUser(email, "carol" + System.nanoTime() % 10000));

        UserDto user = userDao.findByEmail(email);
        int userId = user.getUserId();

        userDao.softDeleteUser(userId, "단순 변심");

        UserDto deleted = userDao.findByEmailIncludeDeleted(email);
        assertThat(deleted).isNotNull();
        assertThat(deleted.getDeletedAt()).isNotNull();
        assertThat(deleted.getDeleteReason()).isEqualTo("단순 변심");

        userDao.restoreUser(userId);

        UserDto restored = userDao.findByEmailIncludeDeleted(email);
        assertThat(restored.getDeletedAt()).isNull();
        assertThat(restored.getDeleteReason()).isNull();
        assertThat(userDao.findByEmail(email)).isNotNull();
    }

    @Test
    @DisplayName("updateForcePwChange 로 Y/N 전환이 정상 동작한다")
    void updateForcePwChange_toggle() {
        String email = "dave-" + UUID.randomUUID() + "@test.com";
        userDao.insertUser(newUser(email, "dave" + System.nanoTime() % 10000));
        int userId = userDao.findByEmail(email).getUserId();

        userDao.updateForcePwChange(userId, "Y");
        assertThat(userDao.findByEmail(email).getForcePwChange()).isEqualTo("Y");

        userDao.updateForcePwChange(userId, "N");
        assertThat(userDao.findByEmail(email).getForcePwChange()).isEqualTo("N");
    }

    @Test
    @DisplayName("updateLoginFail 20회 누적 시 ACCOUNT_LOCKED 가 Y 로 전환된다(같은 IP 5회 제한은 AuthService 가 따로 한다)")
    void updateLoginFail_locksAccountAtTwenty() {
        String email = "eve-" + UUID.randomUUID() + "@test.com";
        userDao.insertUser(newUser(email, "eve" + System.nanoTime() % 10000));

        for (int i = 0; i < 19; i++) {
            userDao.updateLoginFail(email);
        }
        UserDto afterNineteen = userDao.findByEmail(email);
        assertThat(afterNineteen.getLoginFailCnt()).isEqualTo(19);
        // 5번에 계정을 잠그면 남이 일부러 틀려 내 계정을 잠글 수 있었다
        assertThat(afterNineteen.getAccountLocked()).isEqualTo("N");
        assertThat(afterNineteen.getLockedUntil()).isNull();

        userDao.updateLoginFail(email);

        UserDto user = userDao.findByEmail(email);
        assertThat(user.getLoginFailCnt()).isEqualTo(20);
        assertThat(user.getAccountLocked()).isEqualTo("Y");
        assertThat(user.getLockedUntil()).isNotNull();
    }

    @Test
    @DisplayName("resetLoginFail 호출 시 카운트와 잠금이 초기화된다")
    void resetLoginFail_clears() {
        String email = "frank-" + UUID.randomUUID() + "@test.com";
        userDao.insertUser(newUser(email, "frank" + System.nanoTime() % 10000));

        for (int i = 0; i < 3; i++) userDao.updateLoginFail(email);
        userDao.resetLoginFail(email);

        UserDto user = userDao.findByEmail(email);
        assertThat(user.getLoginFailCnt()).isZero();
        assertThat(user.getAccountLocked()).isEqualTo("N");
    }

    @Test
    @DisplayName("findByEmailVerifyToken 후 updateEmailVerified 호출 시 Y로 전환")
    void emailVerification_flow() {
        String email = "grace-" + UUID.randomUUID() + "@test.com";
        UserDto dto = newUser(email, "grace" + System.nanoTime() % 10000);
        String verifyToken = dto.getEmailVerifyToken();
        userDao.insertUser(dto);

        UserDto found = userDao.findByEmailVerifyToken(verifyToken);
        assertThat(found).isNotNull();
        assertThat(found.getEmail()).isEqualTo(email);

        userDao.updateEmailVerified(verifyToken);

        UserDto verified = userDao.findByEmail(email);
        assertThat(verified.getEmailVerified()).isEqualTo("Y");
    }

    @Autowired
    private SqlSession sqlSession;

    // MyBatis 테스트 트랜잭션과 같은 커넥션으로 SQL 을 실행한다(끝나면 함께 롤백된다).
    // new JdbcTemplate(dataSource) 는 다른 커넥션이라 아직 커밋 안 된 회원 행을 보지 못한다.
    private JdbcTemplate jdbc() {
        return new JdbcTemplate(new SingleConnectionDataSource(sqlSession.getConnection(), true));
    }

    @Test
    @DisplayName("[V4] 같은 종목을 관심종목에 두 번 넣어도 한 번만 저장된다(INSERT IGNORE + 유니크 키)")
    void insertWatchlist_ignoresDuplicate() {
        JdbcTemplate jdbc = jdbc();
        String email = "watch-" + UUID.randomUUID() + "@test.com";
        userDao.insertUser(newUser(email, "w" + System.nanoTime() % 100000));
        int userId = userDao.findByEmail(email).getUserId();
        String ticker = "T" + (System.nanoTime() % 100000);
        jdbc.update("INSERT INTO STOCK_ITEM (TICKER, ITEM_NM) VALUES (?, '테스트종목')", ticker);
        int itemId = jdbc.queryForObject("SELECT ITEM_ID FROM STOCK_ITEM WHERE TICKER = ?", Integer.class, ticker);

        userDao.insertWatchlist(userId, itemId);
        userDao.insertWatchlist(userId, itemId);

        assertThat(userDao.selectWatchlist(userId)).hasSize(1);
    }

    @Test
    @DisplayName("[개인정보 파기] 복구 기간이 지난 탈퇴 회원은 지워지고, 채팅·본인인증 기록에서 이메일이 사라진다")
    void purge_removesPersonalData() {
        JdbcTemplate jdbc = jdbc();
        String email = "gone-" + UUID.randomUUID() + "@test.com";
        userDao.insertUser(newUser(email, "g" + System.nanoTime() % 100000));
        int userId = userDao.findByEmail(email).getUserId();
        jdbc.update("INSERT INTO CHAT_MESSAGE (TICKER, USER_EMAIL, NICKNAME, CONTENT) VALUES ('005930', ?, '닉', '안녕')", email);
        String impUid = "imp_" + System.nanoTime();
        jdbc.update("INSERT INTO CERTIFICATION_USE (IMP_UID, USER_EMAIL, PURPOSE) VALUES (?, ?, 'SIGNUP')", impUid, email);

        userDao.softDeleteUser(userId, "테스트 탈퇴");
        // 아직 14일이 안 지났으면 대상이 아니다.
        assertThat(userDao.selectPurgeTargets()).noneMatch(u -> u.getUserId() == userId);
        jdbc.update("UPDATE USERS SET DELETED_AT = NOW() - INTERVAL 15 DAY WHERE USER_ID = ?", userId);
        // JDBC 로 직접 바꾼 값은 MyBatis 1차 캐시가 모르므로 비운다(안 비우면 앞의 빈 조회 결과를 그대로 돌려준다).
        sqlSession.clearCache();
        assertThat(userDao.selectPurgeTargets()).anyMatch(u -> u.getUserId() == userId && email.equals(u.getEmail()));

        userDao.purgeWatchlist(userId);
        userDao.purgePriceAlerts(userId);
        userDao.anonymizeChatMessages(email);
        userDao.clearCertificationEmail(email);
        userDao.hardDeleteUser(userId);

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM USERS WHERE USER_ID = ?", Integer.class, userId)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM CHAT_MESSAGE WHERE USER_EMAIL = ?", Integer.class, email)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM CERTIFICATION_USE WHERE IMP_UID = ? AND USER_EMAIL IS NULL",
                Integer.class, impUid)).isEqualTo(1);
        // 파기 후에는 같은 이메일로 다시 가입할 수 있다.
        userDao.insertUser(newUser(email, "n" + System.nanoTime() % 100000));
        assertThat(userDao.checkEmailExists(email)).isEqualTo(1);
    }

    @Test
    @DisplayName("[개인정보 파기] 탈퇴하지 않은 회원은 hardDeleteUser 로도 지워지지 않는다")
    void hardDelete_onlyDeletedUsers() {
        String email = "alive-" + UUID.randomUUID() + "@test.com";
        userDao.insertUser(newUser(email, "a" + System.nanoTime() % 100000));
        int userId = userDao.findByEmail(email).getUserId();

        userDao.hardDeleteUser(userId);

        assertThat(userDao.findByEmail(email)).isNotNull();
    }
}
