package com.stock.dashboard.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Date;
import java.util.Map;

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

            Map<String, String> tokens = authService.login(req);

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

            Map<String, String> tokens = authService.login(req);

            assertThat(tokens.get("forcePwChange")).isEqualTo("Y");
        }

        @Test
        @DisplayName("존재하지 않는 이메일이면 예외를 던진다")
        void login_emailNotFound() {
            when(userDao.findByEmail("nouser@test.com")).thenReturn(null);

            UserLoginRequest req = new UserLoginRequest();
            req.setEmail("nouser@test.com");
            req.setPassword("P@ssw0rd!");

            assertThatThrownBy(() -> authService.login(req))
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

            assertThatThrownBy(() -> authService.login(req))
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

            assertThatThrownBy(() -> authService.login(req))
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

            assertThatThrownBy(() -> authService.login(req))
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

            authService.signup(req);

            org.mockito.ArgumentCaptor<UserDto> saved = org.mockito.ArgumentCaptor.forClass(UserDto.class);
            verify(userDao).insertUser(saved.capture());
            assertThat(saved.getValue().getName()).isEqualTo("홍길동");
            assertThat(saved.getValue().getPhone()).isEqualTo("01012345678");
            verify(emailService).sendVerificationEmail(eq("new@test.com"), anyString());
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

            Map<String, String> tokens = authService.login(loginReq("me@test.com", "P@ssw0rd!"));

            assertThat(tokens).containsEntry("accessToken", "a");
            verify(userDao, times(2)).resetLoginFail("me@test.com"); // 잠금 해제 1번 + 로그인 성공 1번
        }

        @Test
        @DisplayName("잠금 시간 안이면 올바른 비밀번호라도 15분 제한 안내")
        void lockActive_rejects() {
            UserDto user = activeUser("me@test.com", "P@ssw0rd!");
            user.setAccountLocked("Y");
            user.setLockedUntil(new Date(System.currentTimeMillis() + 60_000));
            when(userDao.findByEmail("me@test.com")).thenReturn(user);

            assertThatThrownBy(() -> authService.login(loginReq("me@test.com", "P@ssw0rd!")))
                    .hasMessageContaining("15분간");
            verify(userDao, never()).resetLoginFail(anyString());
        }

        @Test
        @DisplayName("5번째로 틀리면 잠금 안내(남은 시도 0회라고 하지 않는다)")
        void fifthFailure_locks() {
            UserDto user = activeUser("me@test.com", "P@ssw0rd!");
            user.setLoginFailCnt(4);
            when(userDao.findByEmail("me@test.com")).thenReturn(user);

            assertThatThrownBy(() -> authService.login(loginReq("me@test.com", "wrong")))
                    .hasMessageContaining("15분간");
            verify(userDao).updateLoginFail("me@test.com");
        }
    }
}
