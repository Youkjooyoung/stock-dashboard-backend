package com.stock.dashboard.security;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.context.annotation.Import;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import com.stock.dashboard.dao.UserDao;

@WebMvcTest(controllers = SecurityConfigAuthorizationTest.TestEndpoints.class)
@Import({
        SecurityConfig.class,
        JwtAuthFilter.class,
        SecurityConfigAuthorizationTest.TestEndpoints.class
})
class SecurityConfigAuthorizationTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private JwtUtil jwtUtil;

    @MockitoBean
    private UserDao userDao;

    @Test
    void latestPricesRemainPublic() throws Exception {
        mockMvc.perform(get("/api/stock/prices"))
                .andExpect(status().isOk());
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk());
    }

    @Test
    @org.junit.jupiter.api.DisplayName("컨트롤러 전에 난 오류(413·405·415)의 /error 디스패치는 403 으로 바뀌지 않는다")
    void errorDispatchIsNotForbidden() throws Exception {
        mockMvc.perform(get("/api/stock/prices").with(request -> {
                    request.setDispatcherType(jakarta.servlet.DispatcherType.ERROR);
                    return request;
                }))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/stock/collect").with(request -> {
                    request.setDispatcherType(jakarta.servlet.DispatcherType.ERROR);
                    return request;
                }))
                .andExpect(status().isOk());
    }

    @Test
    @org.junit.jupiter.api.DisplayName("[보안] 액세스 토큰 없이도(만료 후) 로그아웃할 수 있다(리프레시 토큰이 남지 않게)")
    void logoutWorksWithoutAccessToken() throws Exception {
        mockMvc.perform(post("/api/auth/logout"))
                .andExpect(status().isOk());
    }

    @Test
    @org.junit.jupiter.api.DisplayName("공지 목록(GET)은 로그인 없이 보이고, 관리자 공지 쓰기는 막힌다")
    void anonymousUserCanReadNoticesOnly() throws Exception {
        mockMvc.perform(get("/api/notices"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/admin/notices"))
                .andExpect(status().isForbidden());
    }

    @Test
    void anonymousUserCannotReadOperationalMetrics() throws Exception {
        mockMvc.perform(get("/actuator/env"))
                .andExpect(status().isForbidden());
    }

    @Test
    void anonymousUserCannotStartCollection() throws Exception {
        mockMvc.perform(post("/api/stock/prices/005930/collect"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/stock/collect"))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(roles = "USER")
    void normalUserCannotStartCollection() throws Exception {
        mockMvc.perform(post("/api/stock/prices/005930/collect"))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void adminCanStartCollection() throws Exception {
        mockMvc.perform(post("/api/stock/prices/005930/collect"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/stock/collect"))
                .andExpect(status().isOk());
        mockMvc.perform(get("/actuator/env"))
                .andExpect(status().isOk());
    }

    @RestController
    static class TestEndpoints {

        @GetMapping("/api/stock/prices")
        void prices() {
        }

        @GetMapping("/actuator/health")
        void health() {
        }

        @GetMapping("/api/notices")
        void notices() {
        }

        @PostMapping("/api/admin/notices")
        void writeNotice() {
        }

        @GetMapping("/actuator/env")
        void env() {
        }

        @PostMapping("/api/stock/prices/{ticker}/collect")
        void collectTicker() {
        }

        @PostMapping("/api/stock/collect")
        void collect() {
        }

        @PostMapping("/api/auth/logout")
        void logout() {
        }
    }
}
