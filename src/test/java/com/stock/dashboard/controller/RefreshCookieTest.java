package com.stock.dashboard.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.HashMap;
import java.util.Map;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.stock.dashboard.security.JwtAuthFilter;
import com.stock.dashboard.service.AuthService;
import com.stock.dashboard.service.IdentityService;
import com.stock.dashboard.service.OAuthLinkStateStore;
import com.stock.dashboard.service.SocialLoginService;

import jakarta.servlet.http.Cookie;

@WebMvcTest(controllers = AuthController.class)
@AutoConfigureMockMvc(addFilters = false)
@ActiveProfiles("test")
@DisplayName("[보안] 리프레시 토큰은 HttpOnly 쿠키로만 주고받는다")
class RefreshCookieTest {

    @Autowired private MockMvc mockMvc;

    @MockitoBean private AuthService authService;
    @MockitoBean private IdentityService identityService;
    @MockitoBean private SocialLoginService socialLoginService;
    @MockitoBean private OAuthLinkStateStore linkStateStore;
    @MockitoBean private JwtAuthFilter jwtAuthFilter;

    private static Map<String, String> tokens() {
        Map<String, String> t = new HashMap<>();
        t.put("accessToken", "access-jwt");
        t.put("refreshToken", "refresh-jwt");
        t.put("email", "me@test.com");
        return t;
    }

    @Test
    @DisplayName("로그인 응답 본문에는 리프레시 토큰이 없고, HttpOnly·Secure·SameSite=Strict 쿠키로 온다")
    void loginSetsHttpOnlyCookie() throws Exception {
        when(authService.login(any(), any())).thenReturn(tokens());

        mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"me@test.com\",\"password\":\"x\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").value("access-jwt"))
                .andExpect(jsonPath("$.refreshToken").doesNotExist())
                .andExpect(header().string("Set-Cookie", Matchers.allOf(
                        Matchers.containsString("refresh_token=refresh-jwt"),
                        Matchers.containsString("HttpOnly"),
                        Matchers.containsString("Secure"),
                        Matchers.containsString("SameSite=Strict"),
                        Matchers.containsString("Path=/api/auth"))));
    }

    @Test
    @DisplayName("갱신은 쿠키의 토큰을 쓰고, 새 토큰을 다시 쿠키로 준다")
    void refreshUsesCookie() throws Exception {
        when(authService.refresh("old-r")).thenReturn(Map.of("accessToken", "new-a", "refreshToken", "new-r"));

        mockMvc.perform(post("/api/auth/refresh").cookie(new Cookie("refresh_token", "old-r")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").value("new-a"))
                .andExpect(jsonPath("$.refreshToken").doesNotExist())
                .andExpect(header().string("Set-Cookie", Matchers.containsString("refresh_token=new-r")));
    }

    @Test
    @DisplayName("로그아웃은 쿠키의 토큰을 무효화하고 쿠키를 지운다")
    void logoutClearsCookie() throws Exception {
        mockMvc.perform(post("/api/auth/logout").cookie(new Cookie("refresh_token", "old-r")))
                .andExpect(status().isOk())
                .andExpect(header().string("Set-Cookie", Matchers.allOf(
                        Matchers.containsString("refresh_token="),
                        Matchers.containsString("Max-Age=0"))));
        verify(authService).logout("old-r");
    }

    @Test
    @DisplayName("본문에 담은 리프레시 토큰은 쓰지 않는다(쿠키만)")
    void refreshIgnoresBodyToken() throws Exception {
        mockMvc.perform(post("/api/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"body-r\"}"));
        verify(authService).refresh(null);
    }

    @Test
    @DisplayName("[보안] 소셜 로그인 시작에 state 가 없으면 거부한다(로그인 CSRF)")
    void socialLoginRequiresState() throws Exception {
        mockMvc.perform(get("/api/auth/kakao/login")).andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/auth/google/login")).andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("[보안] 소셜 code 교환은 JSON POST 로만 받아 쿠키를 준다(GET 링크로 공격자 계정 쿠키를 심는 로그인 CSRF 차단)")
    void socialExchangeOnlyJsonPost() throws Exception {
        when(socialLoginService.kakaoLogin("c1")).thenReturn(new HashMap<>(tokens()));

        mockMvc.perform(post("/api/auth/kakao/exchange").contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"c1\"}"))
                .andExpect(status().isOk())
                .andExpect(header().string("Set-Cookie", Matchers.containsString("refresh_token=refresh-jwt")));

        mockMvc.perform(get("/api/auth/kakao/exchange").param("code", "c1"))
                .andExpect(status().is4xxClientError())
                .andExpect(header().doesNotExist("Set-Cookie"));
        mockMvc.perform(post("/api/auth/google/exchange").contentType(MediaType.APPLICATION_FORM_URLENCODED).param("code", "c1"))
                .andExpect(status().is4xxClientError())
                .andExpect(header().doesNotExist("Set-Cookie"));
    }
}
