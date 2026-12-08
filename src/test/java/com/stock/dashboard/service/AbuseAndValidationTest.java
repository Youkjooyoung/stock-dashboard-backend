package com.stock.dashboard.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.mock.web.MockMultipartFile;

import com.stock.dashboard.dao.AdminDao;
import com.stock.dashboard.dao.PortfolioDao;
import com.stock.dashboard.dao.PriceAlertDao;
import com.stock.dashboard.dao.RefreshTokenDao;
import com.stock.dashboard.dao.StockDao;
import com.stock.dashboard.dao.UserDao;
import com.stock.dashboard.dao.UserSocialDao;
import com.stock.dashboard.dto.PortfolioDto;
import com.stock.dashboard.dto.PriceAlertDto;
import com.stock.dashboard.dto.StockItemDto;
import com.stock.dashboard.dto.StockPriceDto;
import com.stock.dashboard.dto.UserDto;
import com.stock.dashboard.validation.InputValidator;

@DisplayName("[보안] 업로드·관리자·알림·포트폴리오 입력 검사")
class AbuseAndValidationTest {

    private static UserDto user(int id, String email, String role) {
        UserDto u = new UserDto();
        u.setUserId(id);
        u.setEmail(email);
        u.setRole(role);
        return u;
    }

    @Nested
    @DisplayName("프로필 이미지")
    class ImageTest {
        private final UserService userService = new UserService(
                mock(InputValidator.class), mock(StockDao.class), mock(UserDao.class),
                mock(UserSocialDao.class), mock(S3Service.class), mock(KakaoUnlinkClient.class));

        @Test
        @DisplayName("SVG 는 Content-Type 이 image/svg+xml 이어도 거부한다(저장형 XSS)")
        void rejectsSvg() {
            var svg = new MockMultipartFile("file", "a.svg", "image/svg+xml",
                    "<svg xmlns=\"http://www.w3.org/2000/svg\"><script>alert(1)</script></svg>".getBytes());
            assertThatThrownBy(() -> userService.validateImageFile(svg)).hasMessageContaining("이미지만");
        }

        @Test
        @DisplayName("파일명·Content-Type 이 아니라 파일 내용으로 형식을 정한다")
        void detectsByContent() throws Exception {
            byte[] png = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0};
            var file = new MockMultipartFile("file", "evil.html", "text/html", png);
            assertThat(userService.validateImageFile(file))
                    .isEqualTo(new UserService.ImageType(".png", "image/png"));
        }
    }

    @Nested
    @DisplayName("관리자 권한 변경")
    class AdminRoleTest {
        private final AdminDao adminDao = mock(AdminDao.class);
        private final UserDao userDao = mock(UserDao.class);
        private final RefreshTokenDao refreshTokenDao = mock(RefreshTokenDao.class);
        private final AdminService adminService =
                new AdminService(adminDao, mock(EmailService.class), userDao, refreshTokenDao, mock(UserTokenService.class));

        @Test
        @DisplayName("자기 자신의 권한은 바꿀 수 없다")
        void rejectsSelf() {
            when(userDao.findById(1)).thenReturn(user(1, "admin@test.com", "ADMIN"));
            assertThatThrownBy(() -> adminService.updateUserRole("admin@test.com", 1, "USER")).hasMessageContaining("자기 자신");
            verify(adminDao, never()).updateUserRole(anyInt(), any());
        }

        @Test
        @DisplayName("마지막 관리자는 해제할 수 없다")
        void rejectsLastAdmin() {
            when(userDao.findById(2)).thenReturn(user(2, "other@test.com", "ADMIN"));
            when(adminDao.countActiveAdmins()).thenReturn(1);
            assertThatThrownBy(() -> adminService.updateUserRole("admin@test.com", 2, "USER")).hasMessageContaining("마지막 관리자");
            verify(adminDao, never()).updateUserRole(anyInt(), any());
        }

        @Test
        @DisplayName("소셜 대체 이메일 회원에게는 인증 메일을 다시 보내지 않는다")
        void resendVerify_rejectsPlaceholderEmail() throws Exception {
            UserDto kakao = user(4, "kakao_123@kakao.com", "USER");
            kakao.setEmailVerified("N");
            when(userDao.findById(4)).thenReturn(kakao);
            assertThatThrownBy(() -> adminService.resendVerifyEmail(4)).hasMessageContaining("소셜 가입 회원");
        }

        @Test
        @DisplayName("권한을 바꾸면 그 회원의 리프레시 토큰을 지운다")
        void revokesTokens() {
            when(userDao.findById(3)).thenReturn(user(3, "u@test.com", "USER"));
            when(adminDao.updateUserRole(3, "ADMIN")).thenReturn(1);
            adminService.updateUserRole("admin@test.com", 3, "ADMIN");
            verify(adminDao).updateUserRole(3, "ADMIN");
            verify(refreshTokenDao).deleteByUserId(3);
        }

        @Test
        @DisplayName("바꿀 권한을 받아 그 값으로 정한다: 이미 그 권한이면(두 번 클릭) 409, 허용 값이 아니면 400")
        void setsExplicitRole_notToggle() {
            when(userDao.findById(3)).thenReturn(user(3, "u@test.com", "ADMIN"));
            assertThatThrownBy(() -> adminService.updateUserRole("admin@test.com", 3, "ADMIN"))
                    .isInstanceOfSatisfying(com.stock.dashboard.exception.BusinessException.class,
                            e -> assertThat(e.getStatus()).isEqualTo(org.springframework.http.HttpStatus.CONFLICT));
            assertThatThrownBy(() -> adminService.updateUserRole("admin@test.com", 3, "ROOT"))
                    .isInstanceOfSatisfying(com.stock.dashboard.exception.BusinessException.class,
                            e -> assertThat(e.getStatus()).isEqualTo(org.springframework.http.HttpStatus.BAD_REQUEST));
            assertThatThrownBy(() -> adminService.updateUserRole("admin@test.com", 3, null)).hasMessageContaining("USER 또는 ADMIN");
            verify(adminDao, never()).updateUserRole(anyInt(), any());
        }
    }

    @Nested
    @DisplayName("목표가 알림")
    class AlertTest {
        private final PriceAlertDao alertDao = mock(PriceAlertDao.class);
        private final StockDao stockDao = mock(StockDao.class);
        private final UserDao userDao = mock(UserDao.class);
        private final PriceAlertService service =
                new PriceAlertService(alertDao, mock(SimpMessagingTemplate.class), stockDao, userDao,
                        new UserService(mock(InputValidator.class), stockDao, userDao, mock(UserSocialDao.class), mock(S3Service.class), mock(KakaoUnlinkClient.class)));

        private PriceAlertDto alert(String type, String ticker, long price) {
            PriceAlertDto dto = new PriceAlertDto();
            dto.setAlertType(type);
            dto.setTicker(ticker);
            dto.setTargetPrice(price);
            dto.setStockName("<b>가짜 이름</b>");
            dto.setItemId(999);
            return dto;
        }

        @Test
        @DisplayName("목표가에 닿아도 이미 울렸거나 그사이 지워진 알림(UPDATE 0행)은 보내지 않는다")
        void checkAlerts_sendsOnlyWhenRowChanged() {
            SimpMessagingTemplate messaging = mock(SimpMessagingTemplate.class);
            PriceAlertService alertService = new PriceAlertService(alertDao, messaging, stockDao, userDao,
                    new UserService(mock(InputValidator.class), stockDao, userDao, mock(UserSocialDao.class), mock(S3Service.class), mock(KakaoUnlinkClient.class)));
            PriceAlertDto gone = alert("ABOVE", "005930", 1000);
            gone.setAlertId(1); gone.setUserEmail("a@test.com"); gone.setItemId(7);
            PriceAlertDto live = alert("ABOVE", "005930", 1000);
            live.setAlertId(2); live.setUserEmail("b@test.com"); live.setItemId(7);
            StockPriceDto price = new StockPriceDto();
            price.setClpr(2000); price.setItemId(7);
            when(alertDao.selectActiveAlerts()).thenReturn(List.of(gone, live));
            // 같은 종목 알림이 둘이어도 최신 종가는 한 번의 쿼리로 읽고, 종목별 전체 이력은 읽지 않는다.
            when(stockDao.selectLatestPricesByItemIds(List.of(7))).thenReturn(List.of(price));
            when(alertDao.triggerAlert(1)).thenReturn(0);
            when(alertDao.triggerAlert(2)).thenReturn(1);

            alertService.checkAlerts();

            verify(messaging, never()).convertAndSendToUser(org.mockito.ArgumentMatchers.eq("a@test.com"), any(), any());
            verify(messaging).convertAndSendToUser(org.mockito.ArgumentMatchers.eq("b@test.com"), any(), any());
            verify(stockDao, never()).selectPriceByTicker(org.mockito.ArgumentMatchers.anyString());
        }

        @Test
        @DisplayName("ABOVE/BELOW 가 아닌 조건은 거부한다(영원히 안 울리는 알림 방지)")
        void rejectsUnknownType() {
            when(userDao.findByEmail("me@test.com")).thenReturn(user(1, "me@test.com", "USER"));
            assertThatThrownBy(() -> service.addAlert("me@test.com", alert("X", "005930", 1000)))
                    .hasMessageContaining("알림 조건");
        }

        @Test
        @DisplayName("없는 종목은 거부한다")
        void rejectsUnknownTicker() {
            when(userDao.findByEmail("me@test.com")).thenReturn(user(1, "me@test.com", "USER"));
            assertThatThrownBy(() -> service.addAlert("me@test.com", alert("ABOVE", "ZZZZZZ", 1000)))
                    .hasMessageContaining("없는 종목");
        }

        @Test
        @DisplayName("사용자당 50개를 넘으면 거부한다")
        void rejectsOverLimit() {
            when(userDao.findByEmail("me@test.com")).thenReturn(user(1, "me@test.com", "USER"));
            StockItemDto item = new StockItemDto();
            item.setItemId(7); item.setTicker("005930");
            when(stockDao.selectItemByTicker("005930")).thenReturn(item);
            when(alertDao.countActiveByUserId(1)).thenReturn(50);
            assertThatThrownBy(() -> service.addAlert("me@test.com", alert("ABOVE", "005930", 1000)))
                    .hasMessageContaining("최대 50개");
            verify(alertDao, never()).insertAlert(any());
        }

        @Test
        @DisplayName("종목은 요청 값이 아니라 DB 의 ITEM_ID 로 저장한다(이름·티커는 조회 때 STOCK_ITEM 에서)")
        void usesServerStockInfo() {
            when(userDao.findByEmail("me@test.com")).thenReturn(user(1, "me@test.com", "USER"));
            StockItemDto item = new StockItemDto();
            item.setItemId(7); item.setTicker("005930");
            when(stockDao.selectItemByTicker("005930")).thenReturn(item);

            service.addAlert("me@test.com", alert("ABOVE", "005930", 1000));

            ArgumentCaptor<PriceAlertDto> saved = ArgumentCaptor.forClass(PriceAlertDto.class);
            verify(alertDao).insertAlert(saved.capture());
            assertThat(saved.getValue().getItemId()).isEqualTo(7);
            assertThat(saved.getValue().getUserId()).isEqualTo(1);
        }
    }

    @Nested
    @DisplayName("[보안] 소셜 연동 해제")
    class UnlinkTest {
        private final UserDao userDao = mock(UserDao.class);
        private final UserSocialDao socialDao = mock(UserSocialDao.class);
        private final KakaoUnlinkClient kakao = mock(KakaoUnlinkClient.class);
        private final UserService userService = new UserService(
                mock(InputValidator.class), mock(StockDao.class), userDao, socialDao, mock(S3Service.class), kakao);

        private com.stock.dashboard.dto.UserSocialDto link(String provider) {
            com.stock.dashboard.dto.UserSocialDto s = new com.stock.dashboard.dto.UserSocialDto();
            s.setUserId(9);
            s.setProvider(provider);
            return s;
        }

        @Test
        @DisplayName("메일 인증을 안 한 회원은 마지막 소셜 연동을 해제할 수 없다(409, 다시 로그인할 방법이 없어진다)")
        void unverified_cannotRemoveLastLink() {
            UserDto u = user(9, "kakao_123@kakao.com", "USER");
            u.setEmailVerified("N");
            when(userDao.findByEmail("kakao_123@kakao.com")).thenReturn(u);
            when(socialDao.selectByUserId(9)).thenReturn(java.util.List.of(link("KAKAO")));

            assertThatThrownBy(() -> userService.unlinkSocial("kakao_123@kakao.com", "kakao"))
                    .hasMessage("다른 로그인 수단이 없어 해제할 수 없습니다. 다른 소셜 계정을 먼저 연동하거나 이메일 인증을 마친 뒤 해제해 주십시오.")
                    .isInstanceOfSatisfying(com.stock.dashboard.exception.BusinessException.class,
                            e -> assertThat(e.getStatus()).isEqualTo(org.springframework.http.HttpStatus.CONFLICT));
            verify(socialDao, never()).deleteSocial(anyInt(), any());
        }

        @Test
        @DisplayName("다른 소셜 연동이 남거나 메일 인증을 마쳤으면 해제할 수 있다")
        void otherLoginLeft_canUnlink() {
            UserDto unverified = user(9, "kakao_123@kakao.com", "USER");
            unverified.setEmailVerified("N");
            when(userDao.findByEmail("kakao_123@kakao.com")).thenReturn(unverified);
            when(socialDao.selectByUserId(9)).thenReturn(java.util.List.of(link("KAKAO"), link("GOOGLE")));
            userService.unlinkSocial("kakao_123@kakao.com", "kakao");
            verify(socialDao).deleteSocial(9, "KAKAO");

            UserDto verified = user(10, "me@test.com", "USER");
            verified.setEmailVerified("Y");
            when(userDao.findByEmail("me@test.com")).thenReturn(verified);
            userService.unlinkSocial("me@test.com", "google");
            verify(socialDao).deleteSocial(10, "GOOGLE");
        }

        @Test
        @DisplayName("카카오 연동을 해제하면 지운 뒤 카카오 연결 끊기도 부른다(카카오 정책), 다른 연동은 건드리지 않는다")
        void unlink_callsKakaoUnlink() {
            UserDto u = user(9, "me@test.com", "USER");
            u.setEmailVerified("Y");
            when(userDao.findByEmail("me@test.com")).thenReturn(u);
            com.stock.dashboard.dto.UserSocialDto kakaoLink = link("KAKAO");
            kakaoLink.setProviderUserId("4001");
            com.stock.dashboard.dto.UserSocialDto googleLink = link("GOOGLE");
            googleLink.setProviderUserId("g-1");
            when(socialDao.selectByUserId(9)).thenReturn(java.util.List.of(kakaoLink, googleLink));

            userService.unlinkSocial("me@test.com", "kakao");

            org.mockito.InOrder order = org.mockito.Mockito.inOrder(socialDao, kakao);
            order.verify(socialDao).deleteSocial(9, "KAKAO");
            order.verify(kakao).unlinkIfKakao("KAKAO", "4001");
            verify(kakao, never()).unlinkIfKakao("GOOGLE", "g-1");
        }
    }

    @Nested
    @DisplayName("포트폴리오")
    class PortfolioTest {
        private final PortfolioDao portfolioDao = mock(PortfolioDao.class);
        private final UserDao userDao = mock(UserDao.class);
        private final StockDao stockDao = mock(StockDao.class);
        private final PortfolioService service = new PortfolioService(portfolioDao, stockDao, userDao,
                new UserService(mock(InputValidator.class), stockDao, userDao, mock(UserSocialDao.class), mock(S3Service.class), mock(KakaoUnlinkClient.class)));

        private void stubSamsung() {
            StockItemDto samsung = new StockItemDto();
            samsung.setItemId(7); samsung.setTicker("005930");
            when(stockDao.selectItemByTicker("005930")).thenReturn(samsung);
        }

        private PortfolioDto item(double qty, long price, String date) {
            PortfolioDto dto = new PortfolioDto();
            dto.setTicker("005930");
            dto.setStockName("삼성전자");
            dto.setQuantity(qty);
            dto.setBuyPrice(price);
            dto.setBuyDate(date);
            return dto;
        }

        @Test
        @DisplayName("음수 수량·DB 범위를 넘는 매수가·미래 매수일은 500 대신 안내로 막는다")
        void rejectsBadValues() {
            when(userDao.findByEmail("me@test.com")).thenReturn(user(1, "me@test.com", "USER"));
            stubSamsung();
            String tomorrow = LocalDate.now(java.time.ZoneId.of("Asia/Seoul")).plusDays(1).format(DateTimeFormatter.BASIC_ISO_DATE);
            assertThatThrownBy(() -> service.addPortfolio("me@test.com", item(-1, 1000, "20240101"))).hasMessageContaining("보유수량");
            // DECIMAL(10,2) 라 0.001 은 0.00 이 되어 CHECK 위반 500 이 났다
            assertThatThrownBy(() -> service.addPortfolio("me@test.com", item(0.001, 1000, "20240101"))).hasMessageContaining("소수 둘째 자리");
            assertThatThrownBy(() -> service.addPortfolio("me@test.com", item(1.005, 1000, "20240101"))).hasMessageContaining("소수 둘째 자리");
            assertThatThrownBy(() -> service.addPortfolio("me@test.com", item(1, 3_000_000_000L, "20240101"))).hasMessageContaining("매수가");
            assertThatThrownBy(() -> service.addPortfolio("me@test.com", item(1, 1000, tomorrow))).hasMessageContaining("매수일");
            assertThatThrownBy(() -> service.addPortfolio("me@test.com", item(1, 1000, "20241399"))).hasMessageContaining("매수일");
            verify(portfolioDao, never()).insertPortfolio(any());
        }

        @Test
        @DisplayName("정상 값은 STOCK_ITEM 의 ITEM_ID 로 저장한다")
        void savesValid() {
            when(userDao.findByEmail("me@test.com")).thenReturn(user(1, "me@test.com", "USER"));
            when(portfolioDao.countByUserId(1)).thenReturn(0);
            stubSamsung();
            service.addPortfolio("me@test.com", item(10, 72000, "20240102"));
            ArgumentCaptor<PortfolioDto> saved = ArgumentCaptor.forClass(PortfolioDto.class);
            verify(portfolioDao).insertPortfolio(saved.capture());
            assertThat(saved.getValue().getItemId()).isEqualTo(7);
            assertThat(saved.getValue().getUserId()).isEqualTo(1);
        }

        @Test
        @DisplayName("매수일은 서버 시간대가 아니라 한국 날짜로 판단한다(오늘은 허용, 내일은 거부)")
        void buyDate_usesSeoulDate() {
            when(userDao.findByEmail("me@test.com")).thenReturn(user(1, "me@test.com", "USER"));
            when(portfolioDao.countByUserId(1)).thenReturn(0);
            stubSamsung();
            java.util.TimeZone original = java.util.TimeZone.getDefault();
            try {
                java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Etc/GMT+12")); // 한국보다 21시간 늦다
                String todayInSeoul = LocalDate.now(java.time.ZoneId.of("Asia/Seoul")).format(DateTimeFormatter.BASIC_ISO_DATE);
                service.addPortfolio("me@test.com", item(1, 1000, todayInSeoul));
                // 반대로 한국보다 빠른 시간대에서도 한국 기준 내일은 거부한다(두 검사를 합치면 어느 시각에 돌려도 시스템 시간대 버그를 잡는다).
                java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Pacific/Kiritimati")); // 한국보다 5시간 빠르다
                String tomorrowInSeoul = LocalDate.now(java.time.ZoneId.of("Asia/Seoul")).plusDays(1).format(DateTimeFormatter.BASIC_ISO_DATE);
                assertThatThrownBy(() -> service.addPortfolio("me@test.com", item(1, 1000, tomorrowInSeoul))).hasMessageContaining("매수일");
            } finally {
                java.util.TimeZone.setDefault(original);
            }
            verify(portfolioDao).insertPortfolio(any());
        }

        @Test
        @DisplayName("수집하지 않는 종목은 담을 수 없다")
        void rejectsUnknownStock() {
            when(userDao.findByEmail("me@test.com")).thenReturn(user(1, "me@test.com", "USER"));
            assertThatThrownBy(() -> service.addPortfolio("me@test.com", item(1, 1000, "20240102")))
                    .hasMessageContaining("수집 중인 종목만");
            verify(portfolioDao, never()).insertPortfolio(any());
        }

        @Test
        @DisplayName("100개를 넘으면 거부한다")
        void rejectsOverLimit() {
            when(userDao.findByEmail("me@test.com")).thenReturn(user(1, "me@test.com", "USER"));
            stubSamsung();
            when(portfolioDao.countByUserId(1)).thenReturn(100);
            assertThatThrownBy(() -> service.addPortfolio("me@test.com", item(1, 1000, "20240102"))).hasMessageContaining("최대 100개");
            // 동시에 여러 번 보내도 상한을 넘지 않도록, 세기 전에 회원 행을 잠근다.
            org.mockito.InOrder order = org.mockito.Mockito.inOrder(userDao, portfolioDao);
            order.verify(userDao).lockUser(1);
            order.verify(portfolioDao).countByUserId(1);
        }
    }
}
