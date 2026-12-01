package com.stock.dashboard.service;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Date;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.SimpleTransactionStatus;

import com.stock.dashboard.dao.RefreshTokenDao;
import com.stock.dashboard.dao.UserDao;
import com.stock.dashboard.dto.RefreshTokenDto;
import com.stock.dashboard.dto.UserDto;
import com.stock.dashboard.security.JwtUtil;
import com.stock.dashboard.validation.InputValidator;

/**
 * [보안 회귀] 교체된 리프레시 토큰 재사용(도난 의심) 시 "로그인 모두 해제"가 예외 때문에 롤백되던 문제.
 * AuthServiceTest 는 DAO 호출만 보므로, 여기서는 실제 @Transactional 프록시를 붙여 커밋/롤백을 확인한다.
 */
@SpringJUnitConfig(AuthServiceTransactionTest.Config.class)
@DisplayName("AuthService 트랜잭션")
class AuthServiceTransactionTest {

    @Configuration
    @EnableTransactionManagement
    @Import(AuthService.class)
    static class Config {
    }

    @MockitoBean private PlatformTransactionManager txManager;
    @MockitoBean private EmailService emailService;
    @MockitoBean private IdentityService identityService;
    @MockitoBean private InputValidator validator;
    @MockitoBean private JwtUtil jwtUtil;
    @MockitoBean private PortoneService portoneService;
    @MockitoBean private RefreshTokenDao refreshTokenDao;
    @MockitoBean private UserDao userDao;
    @MockitoBean private UserTokenService userTokenService;

    @Autowired private AuthService authService;

    @Test
    @DisplayName("[보안 회귀] 유예가 지난 예전 토큰이 다시 오면 로그인 해제를 커밋한 뒤 거부한다")
    void staleRefreshReuse_commitsRevocation() {
        when(txManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        when(jwtUtil.validateRefreshToken("stolen-r")).thenReturn(true);
        when(jwtUtil.getEmailFromRefresh("stolen-r")).thenReturn("me@test.com");
        UserDto user = new UserDto();
        user.setUserId(1);
        user.setEmail("me@test.com");
        user.setRole("USER");
        when(userDao.findByEmail("me@test.com")).thenReturn(user);
        RefreshTokenDto rotated = new RefreshTokenDto();
        rotated.setUserId(1);
        rotated.setToken("current-r");
        rotated.setPrevToken("stolen-r");
        rotated.setPrevValidUntil(new Date(System.currentTimeMillis() - 1_000)); // 30초 유예가 이미 지남
        when(refreshTokenDao.findByPrevToken("stolen-r")).thenReturn(rotated);

        assertThatThrownBy(() -> authService.refresh("stolen-r")).hasMessageContaining("Refresh Token");

        verify(refreshTokenDao).deleteByUserId(1);
        verify(txManager).commit(any());
        verify(txManager, never()).rollback(any());
    }
}
