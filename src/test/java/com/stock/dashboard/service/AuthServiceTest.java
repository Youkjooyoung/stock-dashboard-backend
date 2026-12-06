package com.stock.dashboard.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import com.stock.dashboard.validation.InputValidator;
import com.stock.dashboard.security.JwtUtil;
import com.stock.dashboard.dao.RefreshTokenDao;
import com.stock.dashboard.dao.UserDao;
import com.stock.dashboard.dto.UserDto;
import com.stock.dashboard.dto.UserLoginRequest;

@ExtendWith(MockitoExtension.class)
@DisplayName("AuthService 단위 테스트")
class AuthServiceTest {

    @Mock private EmailService    emailService;
    @Mock private IdentityService identityService;
    @Mock private InputValidator  validator;
    @Mock private JwtUtil         jwtUtil;
    @Mock private PortoneService  portoneService;
    @Mock private RefreshTokenDao refreshTokenDao;
    @Mock private UserDao         userDao;
    @Mock private UserTokenService userTokenService;
    @Mock private org.springframework.transaction.PlatformTransactionManager txManager;

    @InjectMocks
    private AuthService authService;

    private final BCryptPasswordEncoder realEncoder = new BCryptPasswordEncoder();

    private UserDto activeUser(String email, String rawPassword) {
        UserDto u = new UserDto();
        u.setUserId(1);
        u.setEmail(email);
        u.setPassword(realEncoder.encode(rawPassword));
        u.setEmailVerified("Y");
        u.setAccountLocked("N");
        u.setRole("USER");
        u.setNickname("닉네임");
        u.setName("홍길동");
        u.setPhone("01012345678");
        u.setForcePwChange("N");
        return u;
    }
    @Nested
    @DisplayName("login()")
    class LoginTest {

        @Test
        @DisplayName("정상 로그인 시 accessToken/refreshToken/role을 반환한다")
        void login_success() {
            UserDto user = activeUser("me@test.com", "P@ssw0rd!");
            when(userDao.findByEmail("me@test.com")).thenReturn(user);
            when(jwtUtil.generateAccessToken("me@test.com",  "USER")).thenReturn("access-jwt");
            when(jwtUtil.generateRefreshToken("me@test.com")).thenReturn("refresh-jwt");
            when(jwtUtil.getRefreshExpiredAt()).thenReturn(new Date(System.currentTimeMillis() + 604800000L));

            UserLoginRequest req = new UserLoginRequest();
            req.setEmail("me@test.com");
            req.setPassword("P@ssw0rd!");

            Map<String, String> tokens = authService.login(req, "1.2.3.4");

            assertThat(tokens.get("accessToken")).isEqualTo("access-jwt");
            assertThat(tokens.get("refreshToken")).isEqualTo("refresh-jwt");
            assertThat(tokens.get("role")).isEqualTo("USER");
            assertThat(tokens.get("userId")).isEqualTo("1");
            assertThat(tokens).doesNotContainKey("forcePwChange");
            verify(userDao).resetLoginFail("me@test.com");
            verify(refreshTokenDao).insertRefreshToken(any());
        }

        @Test
        @DisplayName("임시 비밀번호 계정이면 forcePwChange=Y 플래그가 포함된다")
        void login_forcePwChange() {
            UserDto user = activeUser("me@test.com", "TempPw12!");
            user.setForcePwChange("Y");
            when(userDao.findByEmail(anyString())).thenReturn(user);
            when(jwtUtil.generateAccessToken(anyString(), anyString())).thenReturn("a");
            when(jwtUtil.generateRefreshToken(anyString())).thenReturn("r");
            when(jwtUtil.getRefreshExpiredAt()).thenReturn(new Date());

            UserLoginRequest req = new UserLoginRequest();
            req.setEmail("me@test.com");
            req.setPassword("TempPw12!");

            Map<String, String> tokens = authService.login(req, "1.2.3.4");

            assertThat(tokens.get("forcePwChange")).isEqualTo("Y");
        }

        @Test
        @DisplayName("존재하지 않는 이메일이면 예외를 던진다")
        void login_emailNotFound() {
            when(userDao.findByEmail("nouser@test.com")).thenReturn(null);

            UserLoginRequest req = new UserLoginRequest();
            req.setEmail("nouser@test.com");
            req.setPassword("P@ssw0rd!");

            assertThatThrownBy(() -> authService.login(req, "1.2.3.4"))
                    .isInstanceOf(RuntimeException.class)
                    .hasMessageContaining("이메일 또는 비밀번호");
        }

        @Test
        @DisplayName("계정 잠금 상태면 예외를 던진다")
        void login_accountLocked() {
            UserDto user = activeUser("me@test.com", "P@ssw0rd!");
            user.setAccountLocked("Y");
            when(userDao.findByEmail("me@test.com")).thenReturn(user);

            UserLoginRequest req = new UserLoginRequest();
            req.setEmail("me@test.com");
            req.setPassword("P@ssw0rd!");

            assertThatThrownBy(() -> authService.login(req, "1.2.3.4"))
                    .hasMessageContaining("계정이 잠겼습니다");
        }

        @Test
        @DisplayName("이메일 미인증이면 예외를 던진다")
        void login_emailNotVerified() {
            UserDto user = activeUser("me@test.com", "P@ssw0rd!");
            user.setEmailVerified("N");
            when(userDao.findByEmail("me@test.com")).thenReturn(user);

            UserLoginRequest req = new UserLoginRequest();
            req.setEmail("me@test.com");
            req.setPassword("P@ssw0rd!");

            assertThatThrownBy(() -> authService.login(req, "1.2.3.4"))
                    .hasMessageContaining("이메일 인증");
        }

        @Test
        @DisplayName("비밀번호 불일치 시 updateLoginFail 호출 후 남은 시도 횟수 메시지 반환")
        void login_wrongPassword() {
            UserDto user = activeUser("me@test.com", "P@ssw0rd!");
            user.setLoginFailCnt(1);
            when(userDao.findByEmail("me@test.com")).thenReturn(user);

            UserLoginRequest req = new UserLoginRequest();
            req.setEmail("me@test.com");
            req.setPassword("WrongPass!");

            assertThatThrownBy(() -> authService.login(req, "1.2.3.4"))
                    .hasMessageContaining("남은 시도");

            verify(userDao).updateLoginFail("me@test.com");
            verify(userDao, never()).resetLoginFail(anyString());
        }
    }

    @Nested
    @DisplayName("[보안] 가입 검증")
    class SignupTest {
        private Map<String, String> cert(String name, String phone) {
            return Map.of("name", name, "phone", phone, "birth", "1990-01-01");
        }

        @Test
        @DisplayName("가입 요청의 이름·전화번호가 본인인증 결과와 다르면 가입을 막는다")
        void signup_rejectsIdentityMismatch() throws Exception {
            com.stock.dashboard.dto.UserSignupRequest req = new com.stock.dashboard.dto.UserSignupRequest();
            req.setEmail("new@test.com");
            req.setPassword("P@ssw0rd!");
            req.setNickname("newbie");
            req.setName("다른사람");
            req.setPhone("01012345678");
            req.setImpUid("imp_1");
            when(portoneService.getCertification("imp_1")).thenReturn(cert("홍길동", "01012345678"));

            assertThatThrownBy(() -> authService.signup(req))
                    .hasMessageContaining("본인인증 정보와 입력한");
            verify(userDao, never()).insertUser(any());
        }

        @Test
        @DisplayName("주민등록번호 없이 가입되고, 이름·전화번호는 본인인증 결과로 저장된다")
        void signup_withoutResidentNumber() throws Exception {
            com.stock.dashboard.dto.UserSignupRequest req = new com.stock.dashboard.dto.UserSignupRequest();
            req.setEmail("new@test.com");
            req.setPassword("P@ssw0rd!");
            req.setNickname("newbie");
            req.setName("홍길동");
            req.setPhone("01012345678");
            req.setImpUid("imp_1");
            when(portoneService.getCertification("imp_1")).thenReturn(cert("홍길동", "010-1234-5678"));
            when(userTokenService.issue(anyInt(), eq(UserTokenService.EMAIL_VERIFY), any())).thenReturn("verify-token");

            authService.signup(req);

            org.mockito.ArgumentCaptor<UserDto> saved = org.mockito.ArgumentCaptor.forClass(UserDto.class);
            verify(userDao).insertUser(saved.capture());
            assertThat(saved.getValue().getName()).isEqualTo("홍길동");
            assertThat(saved.getValue().getPhone()).isEqualTo("01012345678");
            verify(emailService).sendVerificationEmail("new@test.com", "verify-token");
            // 회원을 먼저 넣고 그 USER_ID 로 본인인증 사용 기록을 남긴다(같은 트랜잭션).
            org.mockito.InOrder order = org.mockito.Mockito.inOrder(userDao, identityService);
            order.verify(userDao).insertUser(any());
            order.verify(identityService).consumeCertification(eq("imp_1"), anyInt(), eq("SIGNUP"));
        }

        @Test
        @DisplayName("[법] 만 14세 미만 인증 결과면 가입하지 않는다")
        void signup_under14_rejected() throws Exception {
            com.stock.dashboard.dto.UserSignupRequest req = new com.stock.dashboard.dto.UserSignupRequest();
            req.setEmail("kid@test.com");
            req.setPassword("P@ssw0rd!");
            req.setNickname("kid");
            req.setName("홍길동");
            req.setPhone("01012345678");
            req.setImpUid("imp_1");
            String turned13Today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Seoul")).minusYears(13).toString();
            when(portoneService.getCertification("imp_1"))
                    .thenReturn(Map.of("name", "홍길동", "phone", "01012345678", "birth", turned13Today));

            assertThatThrownBy(() -> authService.signup(req)).hasMessage("만 14세 미만은 가입할 수 없습니다.");
            verify(userDao, never()).insertUser(any());
            verify(identityService, never()).consumeCertification(anyString(), anyInt(), anyString());
        }

        @Test
        @DisplayName("탈퇴 처리 중인 이메일로는 본인인증을 쓰기 전에 막고 복구를 안내한다")
        void signup_withdrawnEmail_rejectedBeforeCertification() throws Exception {
            com.stock.dashboard.dto.UserSignupRequest req = new com.stock.dashboard.dto.UserSignupRequest();
            req.setEmail("gone@test.com");
            req.setPassword("P@ssw0rd!");
            req.setNickname("newbie");
            req.setImpUid("imp_1");
            UserDto deleted = new UserDto();
            deleted.setDeletedAt(new Date());
            when(userDao.findByEmailIncludeDeleted("gone@test.com")).thenReturn(deleted);

            assertThatThrownBy(() -> authService.signup(req)).hasMessageContaining("계정 복구");
            verify(portoneService, never()).getCertification(any());
            verify(userDao, never()).insertUser(any());
        }
    }

    @Nested
    @DisplayName("[보안] 로그인 잠금 자동 해제")
    class LockTest {
        private UserLoginRequest loginReq(String email, String pw) {
            UserLoginRequest req = new UserLoginRequest();
            req.setEmail(email);
            req.setPassword(pw);
            return req;
        }

        @Test
        @DisplayName("잠금 시간이 지나면 자동으로 풀리고 로그인된다")
        void lockExpired_autoUnlocks() {
            UserDto user = activeUser("me@test.com", "P@ssw0rd!");
            user.setAccountLocked("Y");
            user.setLoginFailCnt(5);
            user.setLockedUntil(new Date(System.currentTimeMillis() - 1000));
            when(userDao.findByEmail("me@test.com")).thenReturn(user);
            when(jwtUtil.generateAccessToken(anyString(), anyString())).thenReturn("a");
            when(jwtUtil.generateRefreshToken(anyString())).thenReturn("r");
            when(jwtUtil.getRefreshExpiredAt()).thenReturn(new Date());

            Map<String, String> tokens = authService.login(loginReq("me@test.com", "P@ssw0rd!"), "1.2.3.4");

            assertThat(tokens).containsEntry("accessToken", "a");
            verify(userDao, times(2)).resetLoginFail("me@test.com"); // 잠금 해제 1번 + 로그인 성공 1번
        }

        @Test
        @DisplayName("잠금 시간 안이면 올바른 비밀번호라도 남은 분 안내")
        void lockActive_rejects() {
            UserDto user = activeUser("me@test.com", "P@ssw0rd!");
            user.setAccountLocked("Y");
            user.setLockedUntil(new Date(System.currentTimeMillis() + 60_000));
            when(userDao.findByEmail("me@test.com")).thenReturn(user);

            assertThatThrownBy(() -> authService.login(loginReq("me@test.com", "P@ssw0rd!"), "1.2.3.4"))
                    .hasMessageContaining("계정이 잠겼습니다. 1분 뒤");
            verify(userDao, never()).resetLoginFail(anyString());
        }

        @Test
        @DisplayName("[보안] 같은 IP 에서 5번 틀리면 그 IP 만 15분 막는다(계정은 잠그지 않음)")
        void fifthFailureFromSameIp_throttlesOnlyThatIp() {
            UserDto user = activeUser("me@test.com", "P@ssw0rd!");
            when(userDao.findByEmail("me@test.com")).thenReturn(user);

            for (int i = 1; i <= 4; i++) {
                assertThatThrownBy(() -> authService.login(loginReq("me@test.com", "wrong"), "6.6.6.6"))
                        .hasMessageContaining("남은 시도");
            }
            assertThatThrownBy(() -> authService.login(loginReq("me@test.com", "wrong"), "6.6.6.6"))
                    .hasMessageContaining("15분 뒤").hasMessageContaining("소셜 로그인");
            // 같은 IP 는 비밀번호가 맞아도 막힌다
            assertThatThrownBy(() -> authService.login(loginReq("me@test.com", "P@ssw0rd!"), "6.6.6.6"))
                    .hasMessageContaining("분 뒤");
        }

        @Test
        @DisplayName("[보안] 남(다른 IP)이 내 계정으로 5번 틀려도 나는 내 IP 에서 로그인할 수 있다")
        void otherIpCanStillLogin() {
            UserDto user = activeUser("me@test.com", "P@ssw0rd!");
            when(userDao.findByEmail("me@test.com")).thenReturn(user);
            when(jwtUtil.generateAccessToken(anyString(), anyString())).thenReturn("a");
            when(jwtUtil.generateRefreshToken(anyString())).thenReturn("r");
            when(jwtUtil.getRefreshExpiredAt()).thenReturn(new Date());

            for (int i = 0; i < 5; i++) {
                assertThatThrownBy(() -> authService.login(loginReq("me@test.com", "wrong"), "6.6.6.6"));
            }
            assertThat(authService.login(loginReq("me@test.com", "P@ssw0rd!"), "1.2.3.4")).containsEntry("accessToken", "a");
        }

        @Test
        @DisplayName("[보안] 동시에 보낸 로그인 요청도 같은 IP 에서는 5번까지만 비밀번호를 비교한다")
        void concurrentFailures_limitedToFive() throws Exception {
            UserDto user = activeUser("me@test.com", "P@ssw0rd!");
            when(userDao.findByEmail("me@test.com")).thenReturn(user);

            int threads = 20;
            ExecutorService pool = Executors.newFixedThreadPool(threads);
            CountDownLatch start = new CountDownLatch(1);
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    try { authService.login(loginReq("me@test.com", "wrong"), "6.6.6.6"); } catch (RuntimeException ignored) { }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> f : futures) f.get();
            pool.shutdown();

            verify(userDao, times(5)).updateLoginFail("me@test.com");
        }

        @Test
        @DisplayName("로그인 성공은 같은 IP 의 실패 횟수에 들어가지 않는다")
        void success_notCountedAsFailure() {
            UserDto user = activeUser("me@test.com", "P@ssw0rd!");
            when(userDao.findByEmail("me@test.com")).thenReturn(user);
            when(jwtUtil.generateAccessToken(anyString(), anyString())).thenReturn("a");
            when(jwtUtil.generateRefreshToken(anyString())).thenReturn("r");
            when(jwtUtil.getRefreshExpiredAt()).thenReturn(new Date());

            for (int i = 0; i < 3; i++) {
                assertThatThrownBy(() -> authService.login(loginReq("me@test.com", "wrong"), "6.6.6.6"));
            }
            authService.login(loginReq("me@test.com", "P@ssw0rd!"), "6.6.6.6");

            assertThatThrownBy(() -> authService.login(loginReq("me@test.com", "wrong"), "6.6.6.6"))
                    .hasMessageContaining("남은 시도: 1회");
        }

        @Test
        @DisplayName("[보안] 비밀번호가 틀리면 이메일 인증 여부를 알려 주지 않는다(가입 여부 노출 방지)")
        void unverifiedWithWrongPassword_doesNotRevealVerification() {
            UserDto user = activeUser("me@test.com", "P@ssw0rd!");
            user.setEmailVerified("N");
            when(userDao.findByEmail("me@test.com")).thenReturn(user);

            assertThatThrownBy(() -> authService.login(loginReq("me@test.com", "wrong"), "1.2.3.4"))
                    .hasMessageContaining("비밀번호가 틀렸습니다")
                    .hasMessageNotContaining("이메일 인증");
        }

    }

    @Nested
    @DisplayName("[보안] 리프레시 토큰 교체·무효화, 메일 발송 제한")
    class TokenAndMailTest {

        private com.stock.dashboard.dto.RefreshTokenDto row(String token, String prev, long prevValidForMs) {
            com.stock.dashboard.dto.RefreshTokenDto dto = new com.stock.dashboard.dto.RefreshTokenDto();
            dto.setTokenId(5);
            dto.setUserId(1);
            dto.setToken(token);
            dto.setPrevValidUntil(prev == null ? null : new Date(System.currentTimeMillis() + prevValidForMs));
            return dto;
        }

        private void givenValidUser(String refreshToken) {
            when(jwtUtil.getEmailFromRefresh(refreshToken)).thenReturn("me@test.com");
            when(userDao.findByEmail("me@test.com")).thenReturn(activeUser("me@test.com", "P@ssw0rd!"));
            when(jwtUtil.generateAccessToken("me@test.com", "USER")).thenReturn("new-a");
        }

        @Test
        @DisplayName("refresh 는 새 리프레시 토큰을 발급하고 DB 의 토큰을 바꾼다(rotation)")
        void refresh_rotatesRefreshToken() {
            givenValidUser("old-r");
            when(refreshTokenDao.findByToken("old-r")).thenReturn(row("old-r", null, 0));
            when(jwtUtil.generateRefreshToken("me@test.com")).thenReturn("new-r");

            Map<String, String> res = authService.refresh("old-r");

            assertThat(res).containsEntry("accessToken", "new-a").containsEntry("refreshToken", "new-r");
            verify(refreshTokenDao).rotate(eq(5), eq("new-r"), any(), eq(30));
        }

        @Test
        @DisplayName("방금(30초 안) 교체된 예전 토큰은 다른 탭의 동시 갱신으로 보고 현재 토큰을 돌려준다")
        void refresh_acceptsJustRotatedTokenWithinGrace() {
            givenValidUser("old-r");
            when(refreshTokenDao.findByToken("old-r")).thenReturn(null);
            when(refreshTokenDao.findByPrevToken("old-r")).thenReturn(row("current-r", "old-r", 20_000));

            Map<String, String> res = authService.refresh("old-r");

            assertThat(res).containsEntry("refreshToken", "current-r");
            verify(refreshTokenDao, never()).deleteByUserId(anyInt());
        }

        @Test
        @DisplayName("[도난 감지] 유예 시간이 지난 예전 토큰이 다시 오면 그 사용자의 로그인을 모두 끊는다")
        void refresh_revokesAllOnStaleReuse() {
            givenValidUser("stolen-r");
            when(refreshTokenDao.findByToken("stolen-r")).thenReturn(null);
            when(refreshTokenDao.findByPrevToken("stolen-r")).thenReturn(row("current-r", "stolen-r", -1_000));

            assertThatThrownBy(() -> authService.refresh("stolen-r")).hasMessageContaining("Refresh Token");
            verify(refreshTokenDao).deleteByUserId(1);
        }

        @Test
        @DisplayName("DB 에 없는 리프레시 토큰은 거부한다")
        void refresh_rejectsUnknownToken() {
            givenValidUser("unknown-r");
            when(refreshTokenDao.findByToken("unknown-r")).thenReturn(null);
            when(refreshTokenDao.findByPrevToken("unknown-r")).thenReturn(null);

            // 프론트는 401·403 일 때만 로그아웃 처리한다. 400 이면 로그인 상태에 갇힌다.
            assertThatThrownBy(() -> authService.refresh("unknown-r"))
                    .isInstanceOf(com.stock.dashboard.exception.BusinessException.class)
                    .extracting("status").isEqualTo(org.springframework.http.HttpStatus.UNAUTHORIZED);
            verify(jwtUtil, never()).generateRefreshToken(anyString());
        }

        @Test
        @DisplayName("비밀번호를 재설정하면 기존 리프레시 토큰을 모두 끊고, 비밀번호 변경 요구 표시도 지운다")
        void resetPassword_revokesRefreshTokens() {
            when(userTokenService.find(UserTokenService.PASSWORD_RESET, "t")).thenReturn(token(1, 60_000));

            authService.resetPassword("t", "NewPass@1");

            verify(userDao).updatePassword(any());
            // 관리자 초기화·복구 뒤 남은 "비밀번호를 바꿔 주세요" 안내가 재설정 뒤에도 계속 떴다.
            verify(userDao).updateForcePwChange(1, "N");
            verify(userTokenService).delete(1, UserTokenService.PASSWORD_RESET);
            verify(refreshTokenDao).deleteByUserId(1);
        }

        @Test
        @DisplayName("만료된 재설정 링크로는 비밀번호를 바꿀 수 없다")
        void resetPassword_rejectsExpired() {
            when(userTokenService.find(UserTokenService.PASSWORD_RESET, "t")).thenReturn(token(1, -1_000));

            assertThatThrownBy(() -> authService.resetPassword("t", "NewPass@1")).hasMessageContaining("만료");
            verify(userDao, never()).updatePassword(any());
        }

        @Test
        @DisplayName("인증 메일 링크: 유효하면 인증 처리하고 토큰을 지우며, 만료·없는 토큰은 false")
        void verifyEmail_checksToken() {
            when(userTokenService.find(UserTokenService.EMAIL_VERIFY, "ok")).thenReturn(token(3, 60_000));
            when(userTokenService.find(UserTokenService.EMAIL_VERIFY, "old")).thenReturn(token(4, -1_000));

            assertThat(authService.verifyEmail("ok")).isTrue();
            verify(userDao).updateEmailVerified(3);
            verify(userTokenService).delete(3, UserTokenService.EMAIL_VERIFY);

            assertThat(authService.verifyEmail("old")).isFalse();
            assertThat(authService.verifyEmail("none")).isFalse();
            verify(userDao, never()).updateEmailVerified(4);
        }

        @Test
        @DisplayName("없는 이메일로 비밀번호 재설정을 요청해도 오류 없이 끝나고 메일을 보내지 않는다(가입 여부 숨김)")
        void forgotPassword_unknownEmailIsSilent() throws Exception {
            when(userDao.findByEmail("nobody@test.com")).thenReturn(null);

            authService.forgotPassword("nobody@test.com");

            verify(emailService, never()).sendPasswordResetEmail(anyString(), anyString());
        }

        @Test
        @DisplayName("같은 회원에게는 1시간에 3통까지만 보낸다(메일 폭탄 방지)")
        void forgotPassword_limitsPerUser() throws Exception {
            when(userDao.findByEmail("me@test.com")).thenReturn(activeUser("me@test.com", "P@ssw0rd!"));
            when(userTokenService.issue(1, UserTokenService.PASSWORD_RESET, UserTokenService.PASSWORD_RESET_TTL)).thenReturn("reset-token");

            for (int i = 0; i < 5; i++) authService.forgotPassword("me@test.com");

            verify(emailService, times(3)).sendPasswordResetEmail(eq("me@test.com"), anyString());
        }

        @Test
        @DisplayName("이미 인증된 이메일에 인증 메일 재발송을 요청해도 오류 없이 끝나고 메일을 보내지 않는다")
        void resendVerify_verifiedIsSilent() throws Exception {
            when(userDao.findByEmail("me@test.com")).thenReturn(activeUser("me@test.com", "P@ssw0rd!"));

            authService.resendVerifyEmail("me@test.com");

            verify(emailService, never()).sendVerificationEmail(anyString(), anyString());
        }

        @Test
        @DisplayName("[보안] 소셜 대체 주소(kakao_123@kakao.com)로는 비밀번호 재설정·인증 메일을 보내지 않는다(그 이름의 메일 계정 주인이 링크를 받는다)")
        void placeholderEmail_getsNoMail() throws Exception {
            UserDto social = activeUser("kakao_123@kakao.com", "P@ssw0rd!");
            social.setEmailVerified("N");
            when(userDao.findByEmail("kakao_123@kakao.com")).thenReturn(social);

            authService.forgotPassword("kakao_123@kakao.com");
            authService.resendVerifyEmail("kakao_123@kakao.com");

            verify(userTokenService, never()).issue(anyInt(), anyString(), any());
            verify(emailService, never()).sendPasswordResetEmail(anyString(), anyString());
            verify(emailService, never()).sendVerificationEmail(anyString(), anyString());
        }
    }

    private static com.stock.dashboard.dto.UserTokenDto token(int userId, long expiresInMs) {
        com.stock.dashboard.dto.UserTokenDto t = new com.stock.dashboard.dto.UserTokenDto();
        t.setUserId(userId);
        t.setExpiresAt(new Date(System.currentTimeMillis() + expiresInMs));
        return t;
    }
}
