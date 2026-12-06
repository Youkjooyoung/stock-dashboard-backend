package com.stock.dashboard.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Date;
import java.util.HashMap;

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
import com.stock.dashboard.dto.UserSocialDto;
import com.stock.dashboard.exception.BusinessException;

@ExtendWith(MockitoExtension.class)
@DisplayName("SocialLoginService 단위 테스트")
class SocialLoginServiceTest {

    @Mock private AuthService   authService;
    @Mock private UserDao       userDao;
    @Mock private UserService   userService;
    @Mock private UserSocialDao userSocialDao;
    @Mock private PlatformTransactionManager txManager;

    private SocialLoginService socialLoginService;

    @BeforeEach
    void setUp() {
        // 외부 HTTP 호출(httpClient)은 쓰지 않는 메서드만 테스트한다.
        socialLoginService = new SocialLoginService(authService, userDao, userService, userSocialDao, null, txManager);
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
    @DisplayName("소셜로 새로 가입하면 그 소셜 계정이 연동된 것으로 기록된다")
    void socialSignup_recordsLink() {
        when(userDao.findByEmailIncludeDeleted(KAKAO_EMAIL)).thenReturn(null);
        when(userDao.findByEmail(KAKAO_EMAIL)).thenReturn(existing("USER"));
        when(authService.issueTokens(any())).thenReturn(new HashMap<>());

        socialLoginService.handleSocialLogin("KAKAO", KAKAO_EMAIL, "123", "닉");

        verify(userDao).insertUser(any());
        verify(userSocialDao).insertSocial(argThat((UserSocialDto d) ->
                d.getUserId() == 7 && "KAKAO".equals(d.getProvider()) && KAKAO_EMAIL.equals(d.getProviderEmail())
                        && "123".equals(d.getProviderUserId())));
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
                .hasMessageContaining("관리자 계정은 소셜 로그인을 사용할 수 없습니다")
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
    void socialSignup_passwordNotTimeBased() {
        when(userDao.findByEmailIncludeDeleted(KAKAO_EMAIL)).thenReturn(null);
        when(userDao.findByEmail(KAKAO_EMAIL)).thenReturn(existing("USER"));
        when(authService.issueTokens(any())).thenReturn(new HashMap<>());
        long before = System.currentTimeMillis();

        socialLoginService.handleSocialLogin("KAKAO", KAKAO_EMAIL, "123", "닉");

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
                .hasMessageContaining("관리자 계정은 소셜 로그인을 사용할 수 없습니다")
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
                .hasMessageNotContaining("복구해주세요");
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
    void socialSignup_rollsBackWhenLinkFails() {
        when(userDao.findByEmailIncludeDeleted(KAKAO_EMAIL)).thenReturn(null);
        when(userDao.findByEmail(KAKAO_EMAIL)).thenReturn(existing("USER"));
        org.mockito.Mockito.doThrow(new RuntimeException("db down")).when(userSocialDao).insertSocial(any());

        assertThatThrownBy(() -> socialLoginService.handleSocialLogin("KAKAO", KAKAO_EMAIL, "123", "닉")).hasMessage("db down");

        verify(userDao).insertUser(any());
        verify(txManager).rollback(any());
        verify(txManager, never()).commit(any());
    }

    @Test
    @DisplayName("code 없이 온 소셜 로그인은 토큰 교환 전에 400 으로 거른다(NPE 로 500 이 나지 않는다)")
    void socialLogin_missingCode_rejected() {
        for (String code : new String[] { null, " " }) {
            assertThatThrownBy(() -> socialLoginService.kakaoLogin(code)).isInstanceOf(BusinessException.class);
            assertThatThrownBy(() -> socialLoginService.googleLogin(code)).isInstanceOf(BusinessException.class);
        }
    }
}
