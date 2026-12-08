package com.stock.dashboard.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Date;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;

import com.stock.dashboard.dao.UserDao;
import com.stock.dashboard.dao.UserSocialDao;
import com.stock.dashboard.dto.UserDto;
import com.stock.dashboard.dto.UserIdentityResultDto;
import com.stock.dashboard.dto.UserSocialDto;
import com.stock.dashboard.exception.BusinessException;
import com.stock.dashboard.security.JwtUtil;
import com.stock.dashboard.validation.InputValidator;

@ExtendWith(MockitoExtension.class)
@DisplayName("SocialLoginService 단위 테스트")
class SocialLoginServiceTest {

    @Mock private AuthService   authService;
    @Mock private UserDao       userDao;
    @Mock private UserService   userService;
    @Mock private UserSocialDao userSocialDao;
    @Mock private PlatformTransactionManager txManager;
    @Mock private IdentityService identityService;
    @Mock private PortoneService  portoneService;
    private final JwtUtil jwtUtil = new JwtUtil("jwt-access-secret-key-for-testing-only-32chars!!", "jwt-refresh-secret-key-for-testing-only-32chars!!");

    private SocialLoginService socialLoginService;

    @BeforeEach
    void setUp() {
        // 외부 HTTP 호출(httpClient)은 쓰지 않는 메서드만 테스트한다.
        socialLoginService = new SocialLoginService(authService, userDao, userService, userSocialDao, null, txManager,
                identityService, new InputValidator(), jwtUtil, portoneService);
    }

    private UserDto user(String role) {
        UserDto u = new UserDto();
        u.setEmail("me@test.com");
        u.setRole(role);
        return u;
    }

    @Test
    @DisplayName("[보안] 관리자 계정은 소셜 연동을 시작할 수 없다(403)")
    void checkLinkAllowed_rejectsAdmin() {
        when(userService.getUser("me@test.com")).thenReturn(user("ADMIN"));

        assertThatThrownBy(() -> socialLoginService.checkLinkAllowed("me@test.com"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("관리자 계정은 소셜 계정을 연동할 수 없습니다")
                .extracting(e -> ((BusinessException) e).getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    @DisplayName("일반 회원은 소셜 연동을 시작할 수 있다")
    void checkLinkAllowed_allowsUser() {
        when(userService.getUser("me@test.com")).thenReturn(user("USER"));

        assertThatCode(() -> socialLoginService.checkLinkAllowed("me@test.com")).doesNotThrowAnyException();
    }

    private static final String KAKAO_EMAIL = "kakao@test.com";

    private UserDto existing(String role) {
        UserDto u = new UserDto();
        u.setUserId(7);
        u.setEmail(KAKAO_EMAIL);
        u.setRole(role);
        return u;
    }

    @Test
    @DisplayName("[법] 처음 온 소셜 사용자는 계정을 만들지 않고, 소셜 신원을 담은 가입 토큰만 준다(쿠키·토큰 발급 없음)")
    void firstSocialLogin_returnsSignupToken() {
        when(userDao.findByEmailIncludeDeleted(KAKAO_EMAIL)).thenReturn(null);

        Map<String, Object> res = socialLoginService.handleSocialLogin("KAKAO", KAKAO_EMAIL, "123", "카카오닉");

        assertThat(res).containsEntry("signupRequired", true).containsEntry("provider", "KAKAO")
                .containsEntry("suggestedNickname", "카카오닉").doesNotContainKeys("accessToken", "refreshToken");
        var claims = jwtUtil.parseSocialSignup((String) res.get("signupToken"));
        assertThat(claims.getSubject()).isEqualTo(KAKAO_EMAIL);
        assertThat(claims.get(JwtUtil.CLAIM_PROVIDER_USER_ID, String.class)).isEqualTo("123");
        verify(userDao, never()).insertUser(any());
        verify(userSocialDao, never()).insertSocial(any());
        verify(authService, never()).issueTokens(any());
    }

    private String signupToken() {
        return jwtUtil.generateSocialSignupToken("KAKAO", "123", KAKAO_EMAIL);
    }

    private void stubCert(String birth) throws Exception {
        when(portoneService.getCertification("imp_1")).thenReturn(Map.of("name", "홍길동", "phone", "010-1234-5678", "birth", birth));
    }

    @Test
    @DisplayName("소셜 가입: 본인인증 이름·전화번호와 고른 닉네임으로 계정을 만들고, 인증 사용 기록·연동을 남긴 뒤 로그인시킨다")
    void socialSignup_createsUserAndLink() throws Exception {
        stubCert("1990-01-01");
        UserDto saved = existing("USER");
        org.mockito.Mockito.doAnswer(inv -> { ((UserDto) inv.getArgument(0)).setUserId(7); return 1; }).when(userDao).insertUser(any());
        when(userDao.findByEmail(KAKAO_EMAIL)).thenReturn(saved);
        when(authService.issueTokens(saved)).thenReturn(new HashMap<>(Map.of("accessToken", "a", "refreshToken", "r", "nickname", "개미")));

        assertThat(socialLoginService.socialSignup(signupToken(), "imp_1", "개미")).containsEntry("accessToken", "a");

        verify(userDao).insertUser(argThat((UserDto u) -> KAKAO_EMAIL.equals(u.getEmail()) && "홍길동".equals(u.getName())
                && "01012345678".equals(u.getPhone()) && "개미".equals(u.getNickname())));
        verify(userDao).updateEmailVerified(7);
        verify(identityService).consumeCertification("imp_1", 7, "SIGNUP");
        verify(userSocialDao).insertSocial(argThat((UserSocialDto d) ->
                d.getUserId() == 7 && "KAKAO".equals(d.getProvider()) && "123".equals(d.getProviderUserId())));
    }

    @Test
    @DisplayName("[법] 소셜 가입: 만 14세 미만이면 403 이고 아무것도 저장하지 않는다")
    void socialSignup_under14_rejected() throws Exception {
        stubCert(java.time.LocalDate.now(java.time.ZoneId.of("Asia/Seoul")).minusYears(13).toString());

        assertThatThrownBy(() -> socialLoginService.socialSignup(signupToken(), "imp_1", "개미"))
                .hasMessage("만 14세 미만은 가입할 수 없습니다.")
                .extracting(e -> ((BusinessException) e).getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
        verify(userDao, never()).findActiveMemberByIdentity(anyString(), anyString());
        verify(userDao, never()).insertUser(any());
        verify(identityService, never()).consumeCertification(anyString(), org.mockito.ArgumentMatchers.anyInt(), anyString());
    }

    @Test
    @DisplayName("소셜 가입: 같은 이름·휴대폰의 회원이 있으면 만들지 않고 가린 이메일로 안내한다")
    void socialSignup_existingMember() throws Exception {
        stubCert("1990-01-01");
        UserIdentityResultDto found = new UserIdentityResultDto();
        found.setEmail("hong@naver.com");
        when(userDao.findActiveMemberByIdentity("홍길동", "01012345678")).thenReturn(found);

        assertThat(socialLoginService.socialSignup(signupToken(), "imp_1", "개미"))
                .containsEntry("existingMember", true).containsEntry("existingProvider", "EMAIL")
                .containsEntry("existingMaskedEmail", "ho***@naver.com");
        verify(userDao, never()).insertUser(any());
    }

    @Test
    @DisplayName("소셜 가입: 만료·위조 토큰은 PortOne 조회 전에 410, 닉네임 형식이 틀리면 400")
    void socialSignup_badTokenOrNickname() throws Exception {
        assertThatThrownBy(() -> socialLoginService.socialSignup(
                new JwtUtil("other-access-secret-key-for-testing-only-32chars!", "other-refresh-secret-key-for-testing-only-32chars")
                        .generateSocialSignupToken("KAKAO", "123", KAKAO_EMAIL), "imp_1", "개미"))
                .extracting(e -> ((BusinessException) e).getStatus()).isEqualTo(HttpStatus.GONE);
        assertThatThrownBy(() -> socialLoginService.socialSignup(jwtUtil.generateVerifyToken(KAKAO_EMAIL), "imp_1", "개미"))
                .extracting(e -> ((BusinessException) e).getStatus()).isEqualTo(HttpStatus.GONE);
        assertThatThrownBy(() -> socialLoginService.socialSignup(signupToken(), "imp_1", "a"))
                .extracting(e -> ((BusinessException) e).getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
        verify(portoneService, never()).getCertification(anyString());
    }

    @Test
    @DisplayName("소셜 가입: 이미 가입된 소셜 계정·이메일이거나 닉네임이 겹치면 409")
    void socialSignup_conflicts() throws Exception {
        stubCert("1990-01-01");
        when(userDao.findByEmailIncludeDeleted(KAKAO_EMAIL)).thenReturn(existing("USER")).thenReturn(null);
        when(userDao.checkNicknameExists("개미")).thenReturn(1);

        for (String expected : new String[] { "이미 가입된 계정입니다. 소셜 로그인을 다시 해 주십시오.", "이미 사용 중인 닉네임입니다." })
            assertThatThrownBy(() -> socialLoginService.socialSignup(signupToken(), "imp_1", "개미"))
                    .hasMessage(expected)
                    .extracting(e -> ((BusinessException) e).getStatus()).isEqualTo(HttpStatus.CONFLICT);
        verify(userDao, never()).insertUser(any());
    }

    @Test
    @DisplayName("소셜 이메일이 바뀌어도(동의 후 실제 주소로) 회원번호로 기존 계정에 로그인하고 새 계정을 만들지 않는다")
    void socialLogin_emailChanged_findsByProviderUserId() {
        UserSocialDto link = new UserSocialDto();
        link.setUserId(7);
        link.setProviderUserId("123");
        when(userSocialDao.selectByProviderAndUserId("KAKAO", "123")).thenReturn(link);
        when(userDao.findByIdIncludeDeleted(7)).thenReturn(existing("USER"));
        when(authService.issueTokens(any())).thenReturn(new HashMap<>());

        socialLoginService.handleSocialLogin("KAKAO", "new-real@test.com", "123", "닉");

        verify(authService).issueTokens(argThat(u -> u.getUserId() == 7));
        verify(userDao, never()).insertUser(any());
        verify(userSocialDao, never()).insertSocial(any());
    }

    @Test
    @DisplayName("회원번호가 없는 예전 연동(V12 이전)은 이메일로 찾고 회원번호를 채운다")
    void socialLogin_legacyLink_fillsProviderUserId() {
        UserSocialDto legacy = new UserSocialDto();
        legacy.setUserId(7);
        when(userSocialDao.selectByProviderAndEmail("KAKAO", KAKAO_EMAIL)).thenReturn(legacy);
        when(userDao.findByIdIncludeDeleted(7)).thenReturn(existing("USER"));
        when(authService.issueTokens(any())).thenReturn(new HashMap<>());

        socialLoginService.handleSocialLogin("KAKAO", KAKAO_EMAIL, "123", "닉");

        verify(userSocialDao).fillProviderUserId(7, "KAKAO", "123");
        verify(userDao, never()).insertUser(any());
    }

    @Test
    @DisplayName("같은 서비스가 이미 연동된 회원이면 연동 기록을 다시 넣지 않는다")
    void socialLogin_alreadyLinked_skipsInsert() {
        when(userDao.findByEmailIncludeDeleted(KAKAO_EMAIL)).thenReturn(existing("USER"));
        when(userSocialDao.checkSocialLink(7, "KAKAO")).thenReturn(1);
        when(authService.issueTokens(any())).thenReturn(new HashMap<>());

        socialLoginService.handleSocialLogin("KAKAO", KAKAO_EMAIL, "123", "닉");

        verify(userSocialDao, never()).insertSocial(any());
    }

    @Test
    @DisplayName("[보안] 연동된 회원이 탈퇴했으면 새 계정을 만들지 않고, 복구할 계정 이메일을 알려 주며 403")
    void socialLogin_linkedUserDeleted_rejects() {
        UserSocialDto link = new UserSocialDto();
        link.setUserId(7);
        when(userSocialDao.selectByProviderAndEmail("KAKAO", "kakao_123@kakao.com")).thenReturn(link);
        UserDto deleted = existing("USER");
        deleted.setEmail("kakao_123@kakao.com");
        deleted.setDeletedAt(new Date());
        when(userDao.findByIdIncludeDeleted(7)).thenReturn(deleted);

        assertThatThrownBy(() -> socialLoginService.handleSocialLogin("KAKAO", "kakao_123@kakao.com", "123", "닉"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("kakao_123@kakao.com")
                .extracting(e -> ((BusinessException) e).getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
        verify(userDao, never()).insertUser(any());
        verify(authService, never()).issueTokens(any());
    }

    @Test
    @DisplayName("[보안] 연동된 회원이 관리자면 소셜 로그인할 수 없다(403)")
    void socialLogin_linkedAdmin_rejects() {
        UserSocialDto link = new UserSocialDto();
        link.setUserId(7);
        when(userSocialDao.selectByProviderAndEmail("KAKAO", KAKAO_EMAIL)).thenReturn(link);
        when(userDao.findByIdIncludeDeleted(7)).thenReturn(existing("ADMIN"));

        assertThatThrownBy(() -> socialLoginService.handleSocialLogin("KAKAO", KAKAO_EMAIL, "123", "닉"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("관리자 계정은 소셜 로그인을 쓸 수 없습니다")
                .extracting(e -> ((BusinessException) e).getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
        verify(authService, never()).issueTokens(any());
    }

    @Test
    @DisplayName("[보안] 남이 먼저 만든 미인증 이메일 가입 계정(NAME 있음)에는 소셜 로그인·연동하지 않는다(403)")
    void socialLogin_unverifiedEmailSignup_rejects() {
        UserDto preHijacked = existing("USER");
        preHijacked.setEmailVerified("N");
        preHijacked.setName("공격자");
        when(userDao.findByEmailIncludeDeleted(KAKAO_EMAIL)).thenReturn(preHijacked);

        assertThatThrownBy(() -> socialLoginService.handleSocialLogin("KAKAO", KAKAO_EMAIL, "123", "닉"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("이메일 인증")
                .extracting(e -> ((BusinessException) e).getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
        verify(authService, never()).issueTokens(any());
        verify(userSocialDao, never()).insertSocial(any());
    }

    @Test
    @DisplayName("연동 기록이 없는 기존 소셜 회원(미인증, NAME 없음)은 로그인되고 연동된다")
    void socialLogin_legacySocialUser_allowed() {
        UserDto legacy = existing("USER");
        legacy.setEmailVerified("N");
        when(userDao.findByEmailIncludeDeleted(KAKAO_EMAIL)).thenReturn(legacy);
        when(authService.issueTokens(any())).thenReturn(new HashMap<>());

        socialLoginService.handleSocialLogin("KAKAO", KAKAO_EMAIL, "123", "닉");

        verify(userSocialDao).insertSocial(any());
    }

    @Test
    @DisplayName("[보안] 소셜 가입 비밀번호는 가입 시각으로 만들지 않는다(추측 불가)")
    void socialSignup_passwordNotTimeBased() throws Exception {
        stubCert("1990-01-01");
        when(userDao.findByEmail(KAKAO_EMAIL)).thenReturn(existing("USER"));
        when(authService.issueTokens(any())).thenReturn(new HashMap<>());
        long before = System.currentTimeMillis();

        socialLoginService.socialSignup(signupToken(), "imp_1", "개미");

        long after = System.currentTimeMillis();
        org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder encoder =
                new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder();
        verify(userDao).insertUser(argThat((UserDto u) -> {
            for (long t = before; t <= after; t++)
                if (encoder.matches("KAKAO_" + t, u.getPassword())) return false;
            return true;
        }));
    }

    @Test
    @DisplayName("[보안] 관리자 이메일과 같은 소셜 이메일로는 로그인할 수 없다(403)")
    void socialLogin_admin_rejects() {
        when(userDao.findByEmailIncludeDeleted(KAKAO_EMAIL)).thenReturn(existing("ADMIN"));

        assertThatThrownBy(() -> socialLoginService.handleSocialLogin("KAKAO", KAKAO_EMAIL, "123", "닉"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("관리자 계정은 소셜 로그인을 쓸 수 없습니다")
                .extracting(e -> ((BusinessException) e).getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
        verify(authService, never()).issueTokens(any());
        verify(userSocialDao, never()).insertSocial(any());
    }

    @Test
    @DisplayName("소셜 대체 이메일 형식만 대체 이메일로 본다(kakao_ 로 시작하는 실제 주소는 메일을 받는다)")
    void isAutoGeneratedEmail() {
        assertThat(EmailService.isAutoGeneratedEmail("kakao_123@kakao.com")).isTrue();
        assertThat(EmailService.isAutoGeneratedEmail("google_456@google.com")).isTrue();
        assertThat(EmailService.isAutoGeneratedEmail("kakao_abc@kakao.com")).isFalse();
        assertThat(EmailService.isAutoGeneratedEmail("kakao_fan@gmail.com")).isFalse();
        assertThat(EmailService.isAutoGeneratedEmail("google_123@gmail.com")).isFalse();
        assertThat(EmailService.isAutoGeneratedEmail("me@kakao.com")).isFalse();
        assertThat(EmailService.isAutoGeneratedEmail("naver_AbC-dEf_123456789xyz@naver.com")).isTrue();
        // 네이버 아이디(20자까지)로 만들 수 있는 실제 메일함은 대체 주소가 아니다.
        assertThat(EmailService.isAutoGeneratedEmail("naver_fan@naver.com")).isFalse();
        assertThat(EmailService.isAutoGeneratedEmail("naver_12345678901234@naver.com")).isFalse();
        assertThat(EmailService.isAutoGeneratedEmail("naver_AbC-dEf_123456789xyz@gmail.com")).isFalse();
        assertThat(EmailService.isAutoGeneratedEmail(null)).isFalse();
    }

    @Test
    @DisplayName("복구 기간(14일)이 지난 탈퇴 계정은 복구 안내가 아니라 만료를 알린다")
    void socialLogin_deletedPastRecovery_saysExpired() {
        UserDto deleted = existing("USER");
        deleted.setDeletedAt(new Date(System.currentTimeMillis() - 15L * 24 * 60 * 60 * 1000));
        when(userDao.findByEmailIncludeDeleted(KAKAO_EMAIL)).thenReturn(deleted);

        assertThatThrownBy(() -> socialLoginService.handleSocialLogin("KAKAO", KAKAO_EMAIL, "123", "닉"))
                .hasMessageContaining("복구 기간(2주)이 지난")
                .hasMessageNotContaining("복구해 주십시오");
    }

    @Test
    @DisplayName("회원이 정한 닉네임은 소셜 이름으로 덮지 않고, 닉네임이 없을 때만 소셜 이름을 쓴다")
    void socialLogin_keepsOwnNickname() {
        when(userDao.findByEmailIncludeDeleted(KAKAO_EMAIL)).thenReturn(existing("USER"));
        when(userSocialDao.checkSocialLink(7, "KAKAO")).thenReturn(1);
        when(authService.issueTokens(any()))
                .thenReturn(new HashMap<>(java.util.Map.of("nickname", "내닉네임")))
                .thenReturn(new HashMap<>(java.util.Map.of("nickname", "")));

        assertThat(socialLoginService.handleSocialLogin("KAKAO", KAKAO_EMAIL, "123", "카카오이름")).containsEntry("nickname", "내닉네임");
        assertThat(socialLoginService.handleSocialLogin("KAKAO", KAKAO_EMAIL, "123", "카카오이름")).containsEntry("nickname", "카카오이름");
    }

    @Test
    @DisplayName("새 회원을 만든 뒤 연동 기록 저장이 실패하면 트랜잭션을 롤백한다(연동 없는 회원이 남지 않는다)")
    void socialSignup_rollsBackWhenLinkFails() throws Exception {
        stubCert("1990-01-01");
        org.mockito.Mockito.doThrow(new RuntimeException("db down")).when(userSocialDao).insertSocial(any());

        assertThatThrownBy(() -> socialLoginService.socialSignup(signupToken(), "imp_1", "개미")).hasMessage("db down");

        verify(userDao).insertUser(any());
        verify(txManager).rollback(any());
        verify(txManager, never()).commit(any());
    }

    @Test
    @SuppressWarnings("unchecked")
    @DisplayName("카카오·구글 서버에 연결하지 못하면 500 이 아니라 502 와 어느 서비스인지 알려 준다")
    void providerConnectionFailure_is502() throws Exception {
        java.net.http.HttpClient http = org.mockito.Mockito.mock(java.net.http.HttpClient.class);
        when(http.send(any(java.net.http.HttpRequest.class), any(java.net.http.HttpResponse.BodyHandler.class)))
                .thenThrow(new java.net.ConnectException("refused"));
        SocialLoginService service = new SocialLoginService(authService, userDao, userService, userSocialDao, http, txManager,
                identityService, new InputValidator(), jwtUtil, portoneService);
        for (String f : new String[] { "kakaoClientId", "kakaoClientSecret", "kakaoRedirectUri", "googleClientId", "googleClientSecret", "googleRedirectUri",
                "naverClientId", "naverClientSecret", "naverRedirectUri" })
            org.springframework.test.util.ReflectionTestUtils.setField(service, f, "x");

        assertThatThrownBy(() -> service.kakaoLogin("c"))
                .hasMessage("카카오 로그인 서버에 연결하지 못했습니다. 잠시 후 다시 시도해 주십시오.")
                .extracting(e -> ((BusinessException) e).getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY);
        assertThatThrownBy(() -> service.googleLogin("c"))
                .hasMessage("구글 로그인 서버에 연결하지 못했습니다. 잠시 후 다시 시도해 주십시오.");
        assertThatThrownBy(() -> service.naverLogin("c", "st"))
                .hasMessage("네이버 로그인 서버에 연결하지 못했습니다. 잠시 후 다시 시도해 주십시오.");
    }

    @Test
    @DisplayName("code 없이 온 소셜 로그인은 토큰 교환 전에 400 으로 거른다(NPE 로 500 이 나지 않는다)")
    void socialLogin_missingCode_rejected() {
        for (String code : new String[] { null, " " }) {
            assertThatThrownBy(() -> socialLoginService.kakaoLogin(code)).isInstanceOf(BusinessException.class);
            assertThatThrownBy(() -> socialLoginService.googleLogin(code)).isInstanceOf(BusinessException.class);
            assertThatThrownBy(() -> socialLoginService.naverLogin(code, "st")).isInstanceOf(BusinessException.class);
            // 네이버는 토큰 요청에 state 가 필요하다. 없으면 네이버를 부르기 전에 거른다.
            assertThatThrownBy(() -> socialLoginService.naverLogin("c", code)).isInstanceOf(BusinessException.class);
        }
    }

    // ── 네이버 ─────────────────────────────────────────────────

    private static java.net.http.HttpResponse<String> response(Integer status, String body) {
        @SuppressWarnings("unchecked")
        java.net.http.HttpResponse<String> res = org.mockito.Mockito.mock(java.net.http.HttpResponse.class);
        if (status != null) when(res.statusCode()).thenReturn(status);
        when(res.body()).thenReturn(body);
        return res;
    }

    /** 첫 호출은 토큰 교환, 두 번째는 프로필 조회 응답을 돌려주는 HttpClient. */
    private static java.net.http.HttpClient naverHttp(String profileJson) throws Exception {
        java.net.http.HttpResponse<String> token = response(null, "{\"access_token\":\"t\"}");
        java.net.http.HttpResponse<String> profile = response(200, profileJson);
        java.net.http.HttpClient http = org.mockito.Mockito.mock(java.net.http.HttpClient.class);
        org.mockito.Mockito.doReturn(token, profile).when(http).send(any(), any());
        return http;
    }

    private SocialLoginService naverService(java.net.http.HttpClient http) {
        SocialLoginService service = new SocialLoginService(authService, userDao, userService, userSocialDao, http, txManager,
                identityService, new InputValidator(), jwtUtil, portoneService);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "naverClientId", "cid");
        org.springframework.test.util.ReflectionTestUtils.setField(service, "naverClientSecret", "sec");
        org.springframework.test.util.ReflectionTestUtils.setField(service, "naverRedirectUri", "http://localhost/naver");
        return service;
    }

    private static String requestBody(java.net.http.HttpRequest req) throws Exception {
        var sub = java.net.http.HttpResponse.BodySubscribers.ofString(java.nio.charset.StandardCharsets.UTF_8);
        req.bodyPublisher().orElseThrow().subscribe(new java.util.concurrent.Flow.Subscriber<java.nio.ByteBuffer>() {
            @Override public void onSubscribe(java.util.concurrent.Flow.Subscription s) { sub.onSubscribe(s); }
            @Override public void onNext(java.nio.ByteBuffer b) { sub.onNext(java.util.List.of(b)); }
            @Override public void onError(Throwable t) { sub.onError(t); }
            @Override public void onComplete() { sub.onComplete(); }
        });
        return sub.getBody().toCompletableFuture().get();
    }

    @Test
    @DisplayName("네이버: @naver.com 이메일은 그대로 쓰고, 토큰 요청에 state 를 보낸다")
    void naverLogin_naverMail_usedAndStateSent() throws Exception {
        java.net.http.HttpClient http = naverHttp(
                "{\"resultcode\":\"00\",\"message\":\"success\",\"response\":{\"id\":\"abcDEF-123_xyz\",\"email\":\"Me@Naver.com\",\"nickname\":\"개미\"}}");

        Map<String, Object> res = naverService(http).naverLogin("c", "st-123");

        assertThat(res).containsEntry("signupRequired", true).containsEntry("provider", "NAVER")
                .containsEntry("suggestedNickname", "개미");
        verify(userDao).findByEmailIncludeDeleted("Me@Naver.com");
        org.mockito.ArgumentCaptor<java.net.http.HttpRequest> sent = org.mockito.ArgumentCaptor.forClass(java.net.http.HttpRequest.class);
        verify(http, org.mockito.Mockito.times(2)).send(sent.capture(), any());
        assertThat(sent.getAllValues().get(0).uri().toString()).isEqualTo("https://nid.naver.com/oauth2.0/token");
        assertThat(requestBody(sent.getAllValues().get(0))).contains("state=st-123", "code=c", "client_secret=sec");
        assertThat(sent.getAllValues().get(1).headers().firstValue("Authorization")).hasValue("Bearer t");
    }

    @Test
    @DisplayName("네이버: 외부 메일은 인증 여부를 알 수 없어 대체 주소를 쓰고, 별명이 없으면 '네이버 사용자'")
    void naverLogin_externalMail_usesReplacement() throws Exception {
        java.net.http.HttpClient http = naverHttp(
                "{\"resultcode\":\"00\",\"response\":{\"id\":\"abcDEF-123_xyz\",\"email\":\"victim@gmail.com\"}}");

        Map<String, Object> res = naverService(http).naverLogin("c", "st");

        assertThat(res).containsEntry("suggestedNickname", "네이버 사용자");
        verify(userDao).findByEmailIncludeDeleted("naver_abcDEF-123_xyz@naver.com");
        verify(userDao, never()).findByEmailIncludeDeleted("victim@gmail.com");
    }

    @Test
    @DisplayName("네이버: resultcode 가 00 이 아니거나 회원 식별자가 없으면 502")
    void naverLogin_badProfile_is502() throws Exception {
        assertThatThrownBy(() -> naverService(naverHttp("{\"resultcode\":\"024\",\"message\":\"Authentication failed\"}")).naverLogin("c", "st"))
                .hasMessage("네이버 로그인을 확인하지 못했습니다. 다시 로그인해 주십시오.")
                .extracting(e -> ((BusinessException) e).getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY);
        assertThatThrownBy(() -> naverService(naverHttp("{\"resultcode\":\"00\",\"response\":{\"email\":\"me@naver.com\"}}")).naverLogin("c", "st"))
                .hasMessage("네이버 사용자 정보를 확인하지 못했습니다. 다시 로그인해 주십시오.")
                .extracting(e -> ((BusinessException) e).getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY);
    }

    @Test
    @DisplayName("네이버 연동: 로그인한 계정에 NAVER 로 저장하고, 이메일 규칙은 로그인과 같다")
    void linkSocial_naver() throws Exception {
        UserDto me = user("USER");
        me.setUserId(7);
        when(userService.getUser("me@test.com")).thenReturn(me);
        java.net.http.HttpClient http = naverHttp(
                "{\"resultcode\":\"00\",\"response\":{\"id\":\"nid-7\",\"email\":\"other@daum.net\"}}");

        naverService(http).linkSocial("me@test.com", "NAVER", "c", "st");

        verify(userSocialDao).insertSocial(argThat(s -> s.getUserId() == 7 && "NAVER".equals(s.getProvider())
                && "nid-7".equals(s.getProviderUserId()) && "naver_nid-7@naver.com".equals(s.getProviderEmail())));
    }
}
