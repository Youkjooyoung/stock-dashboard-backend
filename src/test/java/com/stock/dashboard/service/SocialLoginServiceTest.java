package com.stock.dashboard.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.HashMap;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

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

    private SocialLoginService socialLoginService;

    @BeforeEach
    void setUp() {
        // 외부 HTTP 호출(httpClient)은 쓰지 않는 메서드만 테스트한다.
        socialLoginService = new SocialLoginService(authService, userDao, userService, userSocialDao, null);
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

        socialLoginService.handleSocialLogin("KAKAO", "KAKAO_", KAKAO_EMAIL, "닉");

        verify(userDao).insertUser(any());
        verify(userSocialDao).insertSocial(argThat((UserSocialDto d) ->
                d.getUserId() == 7 && "KAKAO".equals(d.getProvider()) && KAKAO_EMAIL.equals(d.getProviderEmail())));
    }

    @Test
    @DisplayName("같은 서비스가 이미 연동된 회원이면 연동 기록을 다시 넣지 않는다")
    void socialLogin_alreadyLinked_skipsInsert() {
        when(userDao.findByEmailIncludeDeleted(KAKAO_EMAIL)).thenReturn(existing("USER"));
        when(userSocialDao.checkSocialLink(7, "KAKAO")).thenReturn(1);
        when(authService.issueTokens(any())).thenReturn(new HashMap<>());

        socialLoginService.handleSocialLogin("KAKAO", "KAKAO_", KAKAO_EMAIL, "닉");

        verify(userSocialDao, never()).insertSocial(any());
    }

    @Test
    @DisplayName("[보안] 연동된 회원이 탈퇴했으면 새 계정을 만들지 않고 403")
    void socialLogin_linkedUserDeleted_rejects() {
        UserSocialDto link = new UserSocialDto();
        link.setUserId(7);
        when(userSocialDao.selectByProviderAndEmail("KAKAO", KAKAO_EMAIL)).thenReturn(link);
        when(userDao.findById(7)).thenReturn(null);

        assertThatThrownBy(() -> socialLoginService.handleSocialLogin("KAKAO", "KAKAO_", KAKAO_EMAIL, "닉"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
        verify(userDao, never()).insertUser(any());
    }

    @Test
    @DisplayName("[보안] 관리자 이메일과 같은 소셜 이메일로는 로그인할 수 없다(403)")
    void socialLogin_admin_rejects() {
        when(userDao.findByEmailIncludeDeleted(KAKAO_EMAIL)).thenReturn(existing("ADMIN"));

        assertThatThrownBy(() -> socialLoginService.handleSocialLogin("KAKAO", "KAKAO_", KAKAO_EMAIL, "닉"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("관리자 계정은 소셜 로그인을 사용할 수 없습니다")
                .extracting(e -> ((BusinessException) e).getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
        verify(authService, never()).issueTokens(any());
        verify(userSocialDao, never()).insertSocial(any());
    }

    @Test
    @DisplayName("소셜 대체 이메일 형식만 대체 이메일로 본다")
    void isPlaceholderEmail() {
        assertThat(SocialLoginService.isPlaceholderEmail("kakao_123@kakao.com")).isTrue();
        assertThat(SocialLoginService.isPlaceholderEmail("google_456@google.com")).isTrue();
        assertThat(SocialLoginService.isPlaceholderEmail("kakao_abc@kakao.com")).isFalse();
        assertThat(SocialLoginService.isPlaceholderEmail("me@kakao.com")).isFalse();
        assertThat(SocialLoginService.isPlaceholderEmail(null)).isFalse();
    }
}
