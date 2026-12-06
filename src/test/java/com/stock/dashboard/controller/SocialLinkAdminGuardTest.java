package com.stock.dashboard.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.stock.dashboard.exception.BusinessException;
import com.stock.dashboard.security.JwtAuthFilter;
import com.stock.dashboard.service.AuthService;
import com.stock.dashboard.service.IdentityService;
import com.stock.dashboard.service.OAuthLinkStateStore;
import com.stock.dashboard.service.SocialLoginService;

@WebMvcTest(controllers = AuthController.class)
@AutoConfigureMockMvc(addFilters = false)
@ActiveProfiles("test")
@DisplayName("[보안] 관리자 계정은 소셜 연동을 시작할 수 없다")
class SocialLinkAdminGuardTest {

    @Autowired private MockMvc mockMvc;

    @MockitoBean private AuthService authService;
    @MockitoBean private IdentityService identityService;
    @MockitoBean private SocialLoginService socialLoginService;
    @MockitoBean private OAuthLinkStateStore linkStateStore;
    @MockitoBean private JwtAuthFilter jwtAuthFilter;

    @Test
    @DisplayName("연동 불가 계정이면 403을 주고 state 를 발급하지 않는다")
    void startLinkRejectedBeforeIssuingState() throws Exception {
        doThrow(new BusinessException(HttpStatus.FORBIDDEN, "관리자 계정은 소셜 계정을 연동할 수 없습니다."))
                .when(socialLoginService).checkLinkAllowed(any());

        mockMvc.perform(post("/api/auth/link/kakao/start"))
                .andExpect(status().isForbidden());
        verify(linkStateStore, never()).issue(any(), any());
    }
}
