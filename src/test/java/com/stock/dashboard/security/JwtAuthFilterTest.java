package com.stock.dashboard.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import com.stock.dashboard.dao.UserDao;
import com.stock.dashboard.dto.UserDto;

@ExtendWith(MockitoExtension.class)
@DisplayName("[보안] JwtAuthFilter: 관리자 토큰은 DB 의 현재 권한을 따른다")
class JwtAuthFilterTest {

    @Mock private JwtUtil jwtUtil;
    @Mock private UserDao userDao;
    @InjectMocks private JwtAuthFilter filter;

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private Authentication run(String role) throws Exception {
        when(jwtUtil.validateAccessToken("t")).thenReturn(true);
        when(jwtUtil.getEmailFromAccess("t")).thenReturn("me@test.com");
        when(jwtUtil.getRoleFromAccess("t")).thenReturn(role);
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.addHeader("Authorization", "Bearer t");
        filter.doFilter(req, new MockHttpServletResponse(), new MockFilterChain());
        return SecurityContextHolder.getContext().getAuthentication();
    }

    private static UserDto user(String role) {
        UserDto u = new UserDto();
        u.setEmail("me@test.com");
        u.setRole(role);
        return u;
    }

    @Test
    @DisplayName("권한이 회수된 관리자의 토큰은 USER 권한만 갖는다")
    void demotedAdmin_getsUserRole() throws Exception {
        when(userDao.findByEmail("me@test.com")).thenReturn(user("USER"));

        assertThat(run("ADMIN").getAuthorities()).extracting(GrantedAuthority::getAuthority).containsExactly("ROLE_USER");
    }

    @Test
    @DisplayName("탈퇴했거나 없는 관리자의 토큰은 인증하지 않는다")
    void deletedAdmin_notAuthenticated() throws Exception {
        when(userDao.findByEmail("me@test.com")).thenReturn(null);

        assertThat(run("ADMIN")).isNull();
    }

    @Test
    @DisplayName("현재도 관리자면 ADMIN 권한")
    void activeAdmin_keepsAdminRole() throws Exception {
        when(userDao.findByEmail("me@test.com")).thenReturn(user("ADMIN"));

        assertThat(run("ADMIN").getAuthorities()).extracting(GrantedAuthority::getAuthority).containsExactly("ROLE_ADMIN");
    }

    @Test
    @DisplayName("일반 사용자 토큰은 DB 를 조회하지 않는다")
    void userToken_noDbLookup() throws Exception {
        assertThat(run("USER").getAuthorities()).extracting(GrantedAuthority::getAuthority).containsExactly("ROLE_USER");
        verify(userDao, never()).findByEmail(anyString());
    }
}
