package com.stock.dashboard.service;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;


import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import com.stock.dashboard.validation.InputValidator;
import com.stock.dashboard.dao.StockDao;
import com.stock.dashboard.dao.UserDao;
import com.stock.dashboard.dao.UserSocialDao;
import com.stock.dashboard.dto.UserDto;

@ExtendWith(MockitoExtension.class)
@DisplayName("UserService 단위 테스트")
class UserServiceTest {

    @Mock private InputValidator validator;
    @Mock private StockDao       stockDao;
    @Mock private UserDao        userDao;
    @Mock private UserSocialDao  userSocialDao;
    @Mock private S3Service      s3Service;

    @InjectMocks
    private UserService userService;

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
    @DisplayName("[보안] 닉네임·로그인 사용자 확인")
    class SecurityRegressionTest {
        @Test
        @DisplayName("다른 회원이 쓰는 닉네임으로 바꾸면 SQL 오류 대신 안내 메시지를 준다")
        void updateNickname_duplicate() {
            when(userDao.findByEmail("me@test.com")).thenReturn(activeUser("me@test.com", "P@ssw0rd!"));
            when(userDao.checkNicknameExists("alice01")).thenReturn(1);

            assertThatThrownBy(() -> userService.updateNickname("me@test.com", "alice01"))
                    .hasMessageContaining("이미 사용 중인 닉네임");
            verify(userDao, never()).updateNickname(any());
        }

        @Test
        @DisplayName("닉네임 중복 확인도 형식부터 본다(형식이 틀린 닉네임에 '사용 가능'을 주지 않는다)")
        void checkNickname_validatesFormat() {
            org.mockito.Mockito.doThrow(new com.stock.dashboard.exception.BusinessException("닉네임 형식"))
                    .when(validator).validateNickname("a!");
            assertThatThrownBy(() -> userService.checkNicknameExists("a!")).hasMessageContaining("닉네임 형식");
            verify(userDao, never()).checkNicknameExists(any());
        }

        @Test
        @DisplayName("로그인 사용자 정보가 없으면 NPE 대신 다시 로그인 안내")
        void missingUser_returnsUnauthorizedMessage() {
            when(userDao.findByEmail("gone@test.com")).thenReturn(null);

            assertThatThrownBy(() -> userService.getWatchlist("gone@test.com"))
                    .isInstanceOf(com.stock.dashboard.exception.BusinessException.class)
                    .hasMessageContaining("다시 로그인");
        }
    }
}
