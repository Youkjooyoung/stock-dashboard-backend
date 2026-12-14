package com.stock.dashboard.dao;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.apache.ibatis.session.SqlSession;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.context.ActiveProfiles;

import com.stock.dashboard.dto.ChatMessageDto;
import com.stock.dashboard.dto.InquiryDto;
import com.stock.dashboard.dto.NoticeDto;
import com.stock.dashboard.dto.PortfolioDto;
import com.stock.dashboard.dto.PriceAlertDto;
import com.stock.dashboard.dto.RefreshTokenDto;
import com.stock.dashboard.dto.StockPriceDto;
import com.stock.dashboard.dto.StoredImageDto;
import com.stock.dashboard.dto.UserSocialDto;
import com.stock.dashboard.dto.UserDto;

/** 리팩토링한 매퍼(ITEM_ID·USER_ID 조인, 관리자 camelCase 키)가 실제 MySQL 스키마에서 도는지 확인한다. */
@MybatisTest
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@EnabledIfEnvironmentVariable(named = "RUN_INTEGRATION_TESTS", matches = "true",
        disabledReason = "Testcontainers 통합 테스트는 CI(Ubuntu) 또는 RUN_INTEGRATION_TESTS=true 환경에서만 실행")
@DisplayName("[DB 리팩토링] 매퍼 통합 테스트")
class SchemaMapperIntegrationTest {

    @Autowired private UserDao userDao;
    @Autowired private PortfolioDao portfolioDao;
    @Autowired private PriceAlertDao alertDao;
    @Autowired private ChatDao chatDao;
    @Autowired private AdminDao adminDao;
    @Autowired private RefreshTokenDao refreshTokenDao;
    @Autowired private InquiryDao inquiryDao;
    @Autowired private NoticeDao noticeDao;
    @Autowired private StockDao stockDao;
    @Autowired private UserSocialDao userSocialDao;
    @Autowired private CertificationUseDao certificationUseDao;
    @Autowired private ImageDao imageDao;
    @Autowired private SqlSession sqlSession;

    private JdbcTemplate jdbc() {
        return new JdbcTemplate(new SingleConnectionDataSource(sqlSession.getConnection(), true));
    }

    private int newUser(String nickname) {
        UserDto dto = new UserDto();
        dto.setEmail(nickname + "-" + UUID.randomUUID() + "@test.com");
        dto.setPassword("x");
        dto.setNickname(nickname + System.nanoTime() % 100000);
        userDao.insertUser(dto);
        return dto.getUserId();
    }

    private int newItem(String ticker, String name) {
        jdbc().update("INSERT INTO STOCK_ITEM (TICKER, ITEM_NM, MARKET) VALUES (?, ?, 'KOSPI')", ticker, name);
        return jdbc().queryForObject("SELECT ITEM_ID FROM STOCK_ITEM WHERE TICKER = ?", Integer.class, ticker);
    }

    @Test
    @DisplayName("포트폴리오: ITEM_ID 로 저장하고 티커·종목명·매수일(yyyyMMdd)을 조인해 돌려준다")
    void portfolio() {
        int userId = newUser("p");
        String ticker = "T" + System.nanoTime() % 100000;
        int itemId = newItem(ticker, "테스트전자");
        PortfolioDto dto = new PortfolioDto();
        dto.setUserId(userId);
        dto.setItemId(itemId);
        dto.setQuantity(3);
        dto.setBuyPrice(1000);
        dto.setBuyDate("20260105");
        portfolioDao.insertPortfolio(dto);

        PortfolioDto got = portfolioDao.selectByUserId(userId).get(0);
        assertThat(got.getTicker()).isEqualTo(ticker);
        assertThat(got.getStockName()).isEqualTo("테스트전자");
        assertThat(got.getBuyDate()).isEqualTo("20260105");
        assertThat(got.getItemId()).isEqualTo(itemId);
    }

    @Test
    @DisplayName("가격 알림: 조회 때 STOCK_ITEM 의 티커·종목명을 붙이고, 관리자 목록 키는 camelCase(userId 포함)")
    void priceAlert() {
        int userId = newUser("a");
        String ticker = "A" + System.nanoTime() % 100000;
        int itemId = newItem(ticker, "알림전자");
        PriceAlertDto dto = new PriceAlertDto();
        dto.setUserId(userId);
        dto.setItemId(itemId);
        dto.setTargetPrice(5000);
        dto.setAlertType("BELOW");
        alertDao.insertAlert(dto);

        PriceAlertDto mine = alertDao.selectByUserId(userId).get(0);
        assertThat(mine.getTicker()).isEqualTo(ticker);
        assertThat(mine.getStockName()).isEqualTo("알림전자");
        assertThat(alertDao.selectActiveAlerts()).anyMatch(a -> ticker.equals(a.getTicker()) && a.getUserEmail() != null);

        Map<String, Object> row = adminDao.selectAllAlerts().stream()
                .filter(r -> ticker.equals(r.get("ticker"))).findFirst().orElseThrow();
        assertThat(row).containsKeys("alertId", "userId", "email", "stockName", "targetPrice", "alertType", "isTriggered", "createdAt");
        // LocalDateTime(시간대 없음)이면 화면이 UTC 값을 한국 시각으로 읽어 9시간 어긋났다.
        assertThat(row.get("createdAt")).isInstanceOf(Date.class);
    }

    @Test
    @DisplayName("가격 알림: triggerAlert 는 아직 안 울린 알림만 바꾼다(두 번째는 0행 → 중복 발송 없음)")
    void triggerAlert_onlyOnce() {
        int userId = newUser("t");
        int itemId = newItem("R" + System.nanoTime() % 100000, "울림전자");
        PriceAlertDto dto = new PriceAlertDto();
        dto.setUserId(userId);
        dto.setItemId(itemId);
        dto.setTargetPrice(5000);
        dto.setAlertType("ABOVE");
        alertDao.insertAlert(dto);
        int alertId = alertDao.selectByUserId(userId).get(0).getAlertId();

        assertThat(alertDao.triggerAlert(alertId)).isEqualTo(1);
        assertThat(alertDao.triggerAlert(alertId)).isZero();
    }

    @Test
    @DisplayName("문의 답변 메일: 탈퇴한 회원의 이메일은 돌려주지 않는다")
    void inquiryWithEmail_excludesDeletedUser() {
        int userId = newUser("q");
        InquiryDto q = new InquiryDto();
        q.setUserId(userId);
        q.setCategory("ETC");
        q.setTitle("문의");
        q.setContent("내용");
        inquiryDao.insertInquiry(q);
        assertThat(inquiryDao.selectWithEmail(q.getInquiryId())).isNotNull();

        userDao.softDeleteUser(userId, "test");

        assertThat(inquiryDao.selectWithEmail(q.getInquiryId())).isNull();
    }

    @Test
    @DisplayName("채팅: 닉네임은 지금 USERS 값, 탈퇴 회원은 '탈퇴한 회원', 관리자 목록 키는 camelCase")
    void chat() {
        int userId = newUser("c");
        String ticker = "C" + System.nanoTime() % 100000;
        int itemId = newItem(ticker, "채팅전자");
        ChatMessageDto msg = new ChatMessageDto();
        msg.setItemId(itemId);
        msg.setSenderId(userId);
        msg.setContent("첫 글");
        chatDao.insertMessage(msg);
        // 실시간으로 보내는 메시지에도 msgId 가 있어야 프론트가 이력과 겹친 메시지를 거른다
        assertThat(msg.getMsgId()).isNotNull();

        jdbc().update("UPDATE USERS SET NICKNAME = '새닉네임' WHERE USER_ID = ?", userId);
        sqlSession.clearCache();
        List<ChatMessageDto> history = chatDao.selectRecentMessages(ticker, 50);
        assertThat(history).hasSize(1);
        assertThat(history.get(0).getNickname()).isEqualTo("새닉네임");
        assertThat(history.get(0).getSenderId()).isEqualTo(userId);
        assertThat(history.get(0).getCreatedAt()).endsWith("Z");

        jdbc().update("UPDATE USERS SET DELETED_AT = NOW() WHERE USER_ID = ?", userId);
        sqlSession.clearCache();
        ChatMessageDto gone = chatDao.selectRecentMessages(ticker, 50).get(0);
        assertThat(gone.getNickname()).isEqualTo("탈퇴한 회원");
        assertThat(gone.getSenderId()).isNull();

        Map<String, Object> row = adminDao.selectAllChats().stream()
                .filter(r -> ticker.equals(r.get("ticker"))).findFirst().orElseThrow();
        assertThat(row).containsKeys("msgId", "userEmail", "content", "createdAt");
        assertThat(row.get("createdAt")).isInstanceOf(Date.class);
    }

    @Test
    @DisplayName("관리자: 탈퇴 회원은 잠금 해제·권한 변경이 0행이고, 통계에서 빠진다")
    void adminActions_skipDeletedUsers() {
        int userId = newUser("d");
        jdbc().update("UPDATE USERS SET ACCOUNT_LOCKED = 'Y' WHERE USER_ID = ?", userId);
        Number lockedBefore = (Number) adminDao.selectStats(new java.util.Date()).get("lockedUsers");

        userDao.softDeleteUser(userId, "test");
        sqlSession.clearCache();

        assertThat(adminDao.unlockAccount(userId)).isZero();
        assertThat(adminDao.updateUserRole(userId, "ADMIN")).isZero();
        assertThat(((Number) adminDao.selectStats(new java.util.Date()).get("lockedUsers")).longValue()).isEqualTo(lockedBefore.longValue() - 1);
    }

    private StockPriceDto price(String ticker, String name, String market, String basDt) {
        StockPriceDto p = new StockPriceDto();
        p.setSrtnCd(ticker);
        p.setItmsNm(name);
        p.setMrktCtg(market);
        p.setBasDt(basDt);
        p.setClpr(1000);
        return p;
    }

    @Test
    @DisplayName("종목 이름·시장은 최신 시세로만 바뀌고, 과거 이력 수집은 옛 이름으로 되돌리지 않는다")
    void upsertStockItem_updatesNameOnlyFromLatest() {
        String ticker = "U" + System.nanoTime() % 100000;
        stockDao.upsertStockItem(price(ticker, "옛이름", "KOSDAQ", "20261201"));
        stockDao.insertStockPrice(price(ticker, "옛이름", "KOSDAQ", "20261201"));

        stockDao.upsertStockItem(price(ticker, "새이름", "KOSPI", "20261202"));
        assertThat(jdbc().queryForMap("SELECT ITEM_NM, MARKET FROM STOCK_ITEM WHERE TICKER = ?", ticker))
                .containsEntry("ITEM_NM", "새이름").containsEntry("MARKET", "KOSPI");

        stockDao.insertStockPrice(price(ticker, "새이름", "KOSPI", "20261202"));
        stockDao.upsertStockItem(price(ticker, "옛이름", "KOSDAQ", "20250102"));
        assertThat(jdbc().queryForObject("SELECT ITEM_NM FROM STOCK_ITEM WHERE TICKER = ?", String.class, ticker)).isEqualTo("새이름");
    }

    @Test
    @DisplayName("일괄 수집 skipExisting: 최근 며칠만 있는 종목은 아직 수집 안 한 것으로 본다")
    void collectedTickers_requireDataNearStart() {
        String recentOnly = "R" + System.nanoTime() % 100000;
        String full = "F" + System.nanoTime() % 100000;
        stockDao.upsertStockItem(price(recentOnly, "최근만", "KOSPI", "20261201"));
        stockDao.insertStockPrice(price(recentOnly, "최근만", "KOSPI", "20261201"));
        stockDao.upsertStockItem(price(full, "처음부터", "KOSPI", "20160104"));
        stockDao.insertStockPrice(price(full, "처음부터", "KOSPI", "20160104"));

        assertThat(stockDao.selectCollectedTickers("20160101", "20261204")).contains(full).doesNotContain(recentOnly);
    }

    // 이메일 가입(SIGNUP 본인인증 기록) 회원을 만들고 가입일을 daysAgo 일 전으로 돌린다
    private int signupUser(String nick, int daysAgo, boolean signupCert) {
        int id = newUser(nick);
        if (signupCert) certificationUseDao.insertUse("imp_" + UUID.randomUUID(), id, "SIGNUP");
        jdbc().update("UPDATE USERS SET CREATED_AT = NOW() - INTERVAL ? DAY WHERE USER_ID = ?", daysAgo, id);
        return id;
    }

    @Test
    @DisplayName("7일 지난 미인증 이메일 가입 계정만 지운다: 인증·최근 가입·소셜 가입·소셜 연동 계정은 남긴다")
    void deleteUnverifiedSignups() {
        int squatter = signupUser("sq", 8, true);
        int verified = signupUser("vf", 8, true);
        jdbc().update("UPDATE USERS SET EMAIL_VERIFIED = 'Y' WHERE USER_ID = ?", verified);
        int recent = signupUser("rc", 1, true);
        int social = signupUser("sc", 8, false);
        int linked = signupUser("lk", 8, true);
        UserSocialDto link = new UserSocialDto();
        link.setUserId(linked);
        link.setProvider("GOOGLE");
        link.setProviderEmail("lk-" + linked + "@test.com");
        userSocialDao.insertSocial(link);

        assertThat(userDao.deleteUnverifiedSignups(7)).isPositive();
        assertThat(jdbc().queryForList("SELECT USER_ID FROM USERS WHERE USER_ID IN (?, ?, ?, ?, ?)", Integer.class,
                squatter, verified, recent, social, linked)).containsExactlyInAnyOrder(verified, recent, social, linked);
    }

    @Test
    @DisplayName("소셜 연동은 회원번호로 찾고, 회원번호는 비어 있을 때만 채운다")
    void userSocial_providerUserId() {
        int userId = newUser("s");
        UserSocialDto dto = new UserSocialDto();
        dto.setUserId(userId);
        dto.setProvider("KAKAO");
        dto.setProviderEmail("s-" + userId + "@test.com");
        userSocialDao.insertSocial(dto);

        assertThat(userSocialDao.fillProviderUserId(userId, "KAKAO", "u" + userId)).isEqualTo(1);
        assertThat(userSocialDao.fillProviderUserId(userId, "KAKAO", "other")).isZero();
        assertThat(userSocialDao.selectByProviderAndUserId("KAKAO", "u" + userId).getUserId()).isEqualTo(userId);
    }

    @Test
    @DisplayName("문의 카테고리·첨부 이미지: 카테고리로 거르고, 이미지는 문의별로 읽고, 회원이 파기되면 함께 지워진다")
    void inquiryCategoryAndImages() {
        int userId = newUser("im");
        InquiryDto q = new InquiryDto();
        q.setUserId(userId);
        q.setCategory("BUG");
        q.setTitle("오류");
        q.setContent("화면이 깨져요");
        inquiryDao.insertInquiry(q);
        String key = "inquiries/" + UUID.randomUUID() + ".png";
        imageDao.insertInquiryImage(q.getInquiryId(), "QUESTION", key);
        imageDao.insertInquiryImage(q.getInquiryId(), "ANSWER", "inquiries/" + UUID.randomUUID() + ".png");

        assertThat(inquiryDao.selectAll(null, "BUG")).extracting(InquiryDto::getInquiryId).contains(q.getInquiryId());
        assertThat(inquiryDao.selectAll(null, "AI")).extracting(InquiryDto::getInquiryId).doesNotContain(q.getInquiryId());
        assertThat(inquiryDao.selectByUserId(userId).get(0).getCategory()).isEqualTo("BUG");
        List<StoredImageDto> images = imageDao.selectInquiryImages(List.of(q.getInquiryId()));
        assertThat(images).extracting(StoredImageDto::getKind).containsExactly("QUESTION", "ANSWER");
        assertThat(images.get(0).getOwnerId()).isEqualTo(q.getInquiryId());
        assertThat(imageDao.selectInquiryImageKeysByUser(userId)).hasSize(2).contains(key);

        assertThat(imageDao.deleteInquiryImages(List.of(images.get(1).getImageId()))).isEqualTo(1);
        userDao.softDeleteUser(userId, "test");
        assertThat(inquiryDao.selectAll(null, "BUG")).extracting(InquiryDto::getInquiryId).doesNotContain(q.getInquiryId());
        jdbc().update("DELETE FROM USERS WHERE USER_ID = ?", userId);
        assertThat(jdbc().queryForObject("SELECT COUNT(*) FROM INQUIRY_IMAGE WHERE S3_KEY = ?", Integer.class, key)).isZero();
    }

    @Test
    @DisplayName("프로필 사진은 읽은 값이 그대로일 때만 바뀌고(NULL 포함), 회원 행 잠금은 USER_ID 를 돌려준다")
    void profileImageCompareAndSet() {
        int userId = newUser("pf");
        assertThat(userDao.updateProfileImageUrl(userId, "https://a", null)).isEqualTo(1);
        assertThat(userDao.updateProfileImageUrl(userId, "https://b", null)).isZero();
        assertThat(userDao.updateProfileImageUrl(userId, "https://b", "https://a")).isEqualTo(1);
        assertThat(userDao.findProfileImageUrl(userId)).isEqualTo("https://b");
        assertThat(userDao.lockUser(userId)).isEqualTo(userId);
    }

    @Test
    @DisplayName("관리자 통계: 오늘 가입자는 넘겨준 오늘 0시 이후에 가입한 회원이다")
    void todaySignupsUsesGivenStart() {
        newUser("ts");
        long now = System.currentTimeMillis();
        long sinceMinuteAgo = ((Number) adminDao.selectStats(new java.util.Date(now - 60_000)).get("todaySignups")).longValue();
        long sinceHourLater = ((Number) adminDao.selectStats(new java.util.Date(now + 3_600_000)).get("todaySignups")).longValue();
        assertThat(sinceMinuteAgo).isPositive();
        assertThat(sinceHourLater).isZero();
    }

    @Test
    @DisplayName("공지 첨부 이미지: 공지별로 읽고 지운다")
    void noticeImages() {
        NoticeDto dto = new NoticeDto();
        dto.setTitle("이미지 공지");
        dto.setContent("내용");
        dto.setPinned("N");
        dto.setSource("ADMIN");
        noticeDao.insertNotice(dto);
        imageDao.insertNoticeImage(dto.getNoticeId(), "notices/" + UUID.randomUUID() + ".png");

        List<StoredImageDto> images = imageDao.selectNoticeImages(List.of(dto.getNoticeId()));
        assertThat(images).hasSize(1);
        assertThat(images.get(0).getOwnerId()).isEqualTo(dto.getNoticeId());
        assertThat(imageDao.deleteNoticeImages(List.of(images.get(0).getImageId()))).isEqualTo(1);
    }

    @Test
    @DisplayName("공지 수정: pinned 를 보내지 않으면(null) 고정 여부를 유지한다")
    void noticeUpdate_keepsPinnedWhenNull() {
        NoticeDto dto = new NoticeDto();
        dto.setTitle("제목");
        dto.setContent("내용");
        dto.setPinned("Y");
        dto.setSource("ADMIN");
        noticeDao.insertNotice(dto);

        dto.setTitle("고친 제목");
        dto.setPinned(null);
        assertThat(noticeDao.updateNotice(dto)).isEqualTo(1);

        assertThat(jdbc().queryForObject("SELECT PINNED FROM NOTICE WHERE NOTICE_ID = ?", String.class, dto.getNoticeId())).isEqualTo("Y");
    }

    @Test
    @DisplayName("관리자 관심 상위·종목 목록 키는 camelCase(ticker 가 비지 않는다)")
    void adminMaps() {
        int userId = newUser("w");
        String ticker = "W" + System.nanoTime() % 100000;
        int itemId = newItem(ticker, "관심전자");
        userDao.insertWatchlist(userId, itemId);

        assertThat(adminDao.selectTopWatchlist()).anyMatch(r -> ticker.equals(r.get("ticker")) && "관심전자".equals(r.get("name")));
        assertThat(adminDao.selectAllStocks()).anyMatch(r -> ticker.equals(r.get("ticker")) && "KOSPI".equals(r.get("market")));
    }

    @Test
    @DisplayName("리프레시 토큰: FOR UPDATE 조회가 MySQL 에서 돌고, 교체 뒤 새 토큰·예전 토큰으로 각각 찾힌다")
    void refreshTokenRotate() {
        int userId = newUser("r");
        RefreshTokenDto dto = new RefreshTokenDto();
        dto.setUserId(userId);
        dto.setToken("old-" + UUID.randomUUID());
        dto.setExpiredAt(new Date(System.currentTimeMillis() + 60_000));
        refreshTokenDao.insertRefreshToken(dto);

        RefreshTokenDto current = refreshTokenDao.findByToken(dto.getToken());
        refreshTokenDao.rotate(current.getTokenId(), "new-" + dto.getToken(), dto.getExpiredAt(), 30);

        assertThat(refreshTokenDao.findByToken(dto.getToken())).isNull();
        assertThat(refreshTokenDao.findByToken("new-" + dto.getToken())).isNotNull();
        assertThat(refreshTokenDao.findByPrevToken(dto.getToken()).getToken()).isEqualTo("new-" + dto.getToken());
    }

    @Test
    @DisplayName("[보안] 포트폴리오·가격 알림은 본인 것만 지워진다")
    void delete_onlyOwnRows() {
        int owner = newUser("o");
        int other = newUser("x");
        int itemId = newItem("O" + System.nanoTime() % 100000, "소유전자");
        PortfolioDto pf = new PortfolioDto();
        pf.setUserId(owner);
        pf.setItemId(itemId);
        pf.setQuantity(1);
        pf.setBuyPrice(1000);
        pf.setBuyDate("20260105");
        portfolioDao.insertPortfolio(pf);
        PriceAlertDto alert = new PriceAlertDto();
        alert.setUserId(owner);
        alert.setItemId(itemId);
        alert.setTargetPrice(5000);
        alert.setAlertType("ABOVE");
        alertDao.insertAlert(alert);
        int portfolioId = portfolioDao.selectByUserId(owner).get(0).getPortfolioId();
        int alertId = alertDao.selectByUserId(owner).get(0).getAlertId();

        portfolioDao.deletePortfolio(portfolioId, other);
        assertThat(alertDao.deleteAlert(alertId, other)).isZero();
        assertThat(portfolioDao.countByUserId(owner)).isEqualTo(1);

        portfolioDao.deletePortfolio(portfolioId, owner);
        assertThat(alertDao.deleteAlert(alertId, owner)).isEqualTo(1);
        assertThat(portfolioDao.countByUserId(owner)).isZero();
    }

    @Test
    @DisplayName("관심종목 최신 시세는 종목마다 그 종목의 마지막 거래일 값이다(전체 마지막 날에 없는 종목도 빠지지 않는다)")
    void latestPricesByItemIds_perItemDate() {
        String a = "LA" + System.nanoTime() % 100000;
        String b = "LB" + System.nanoTime() % 100000;
        stockDao.upsertStockItem(price(a, "에이", "KOSPI", "20261201"));
        stockDao.insertStockPrice(price(a, "에이", "KOSPI", "20261130"));
        stockDao.insertStockPrice(price(a, "에이", "KOSPI", "20261201"));
        stockDao.upsertStockItem(price(b, "비", "KOSPI", "20261130"));
        stockDao.insertStockPrice(price(b, "비", "KOSPI", "20261130"));
        int idA = jdbc().queryForObject("SELECT ITEM_ID FROM STOCK_ITEM WHERE TICKER = ?", Integer.class, a);
        int idB = jdbc().queryForObject("SELECT ITEM_ID FROM STOCK_ITEM WHERE TICKER = ?", Integer.class, b);

        List<StockPriceDto> latest = stockDao.selectLatestPricesByItemIds(List.of(idA, idB));

        assertThat(latest).extracting(StockPriceDto::getSrtnCd, StockPriceDto::getBasDt)
                .containsExactlyInAnyOrder(org.assertj.core.groups.Tuple.tuple(a, "20261201"),
                        org.assertj.core.groups.Tuple.tuple(b, "20261130"));
    }

    @Test
    @DisplayName("시그널: 최근 N거래일 종가와, 기준일을 뺀 직전 365일 고가·저가(0 은 제외)·거래일 수")
    void signalQueries() {
        String t = "SG" + System.nanoTime() % 100000;
        String[][] days = { {"20990101", "1200", "900"}, {"20990102", "1100", "0"}, {"20990105", "1500", "1000"} };
        for (String[] d : days) {
            StockPriceDto p = price(t, "시그널", "KOSPI", d[0]); // 2099년: 다른 테스트 데이터보다 늘 최신
            p.setHipr(Long.parseLong(d[1]));
            p.setLopr(Long.parseLong(d[2]));
            stockDao.upsertStockItem(p);
            stockDao.insertStockPrice(p);
        }
        int id = jdbc().queryForObject("SELECT ITEM_ID FROM STOCK_ITEM WHERE TICKER = ?", Integer.class, t);

        assertThat(stockDao.selectRecentCloses(2)).filteredOn(p -> p.getItemId() == id)
                .extracting(StockPriceDto::getBasDt).containsExactly("20990102", "20990105");

        Map<String, Object> range = stockDao.select52wRange().stream()
                .filter(r -> ((Number) r.get("itemId")).intValue() == id).findFirst().orElseThrow();
        assertThat(((Number) range.get("high")).longValue()).isEqualTo(1200);
        assertThat(((Number) range.get("low")).longValue()).isEqualTo(900);
        assertThat(((Number) range.get("days")).longValue()).isEqualTo(2);
    }

    @Test
    @DisplayName("V14: 같은 소셜 이메일을 다른 회원이 연동해도 중복 키 오류가 나지 않고, 이메일 조회는 한 행만 돌려준다")
    void userSocial_emailNotUnique() {
        String email = "same-" + UUID.randomUUID() + "@test.com";
        for (String nick : List.of("e1", "e2")) {
            UserSocialDto dto = new UserSocialDto();
            dto.setUserId(newUser(nick));
            dto.setProvider("KAKAO");
            dto.setProviderUserId("id-" + UUID.randomUUID());
            dto.setProviderEmail(email);
            userSocialDao.insertSocial(dto);
        }
        assertThat(userSocialDao.selectByProviderAndEmail("KAKAO", email)).isNotNull();
    }

    @Test
    @DisplayName("V16: 소셜 제공자로 NAVER 는 저장되고, 목록에 없는 값은 CHECK 로 거부된다")
    void userSocial_naverProvider() {
        UserSocialDto naver = new UserSocialDto();
        naver.setUserId(newUser("nv"));
        naver.setProvider("NAVER");
        // 네이버 회원 식별자는 앱마다 다른 긴 문자열이다. PROVIDER_USER_ID(64자) 안에 들어가야 한다.
        String naverId = "nv-" + UUID.randomUUID() + "-abcdefghij";
        naver.setProviderUserId(naverId);
        naver.setProviderEmail("nv@naver.com");
        userSocialDao.insertSocial(naver);
        assertThat(userSocialDao.selectByProviderAndUserId("NAVER", naverId).getUserId()).isEqualTo(naver.getUserId());

        UserSocialDto unknown = new UserSocialDto();
        unknown.setUserId(newUser("ln"));
        unknown.setProvider("LINE");
        unknown.setProviderUserId("id-" + UUID.randomUUID());
        unknown.setProviderEmail("ln@test.com");
        assertThatThrownBy(() -> userSocialDao.insertSocial(unknown)).isInstanceOf(DataAccessException.class);
    }
}
