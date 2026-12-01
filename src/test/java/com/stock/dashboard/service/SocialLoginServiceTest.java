package com.stock.dashboard.service;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

import com.stock.dashboard.dto.UserDto;
import com.stock.dashboard.exception.BusinessException;

@ExtendWith(MockitoExtension.class)
@DisplayName("SocialLoginService 단위 테스트")
class SocialLoginServiceTest {

    @Mock private UserService userService;

    private SocialLoginService socialLoginService;

    @BeforeEach
    void setUp() {
        // checkLinkAllowed() 는 userService 만 쓴다.
        socialLoginService = new SocialLoginService(null, null, userService, null, null);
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
}
