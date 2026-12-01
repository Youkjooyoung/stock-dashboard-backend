package com.stock.dashboard.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.time.Duration;
import java.util.Date;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import com.stock.dashboard.dao.UserTokenDao;
import com.stock.dashboard.security.TokenHasher;

class UserTokenServiceTest {

    private final UserTokenDao dao = mock(UserTokenDao.class);
    private final UserTokenService service = new UserTokenService(dao);

    @Test
    @DisplayName("[보안] 메일 링크 토큰은 원문이 아니라 SHA-256 해시로만 저장한다")
    void issueStoresHashOnly() {
        String raw = service.issue(5, UserTokenService.PASSWORD_RESET, Duration.ofHours(1));

        ArgumentCaptor<String> hash = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Date> expires = ArgumentCaptor.forClass(Date.class);
        verify(dao).upsert(eq(5), eq(UserTokenService.PASSWORD_RESET), hash.capture(), expires.capture());
        assertThat(hash.getValue()).isEqualTo(TokenHasher.sha256Hex(raw)).doesNotContain(raw).hasSize(64);
        assertThat(expires.getValue()).isAfter(new Date(System.currentTimeMillis() + 59 * 60_000));
    }

    @Test
    @DisplayName("원문 토큰으로 찾을 때 해시로 조회하고, 빈 토큰은 DB 를 보지 않는다")
    void findByHash() {
        service.find(UserTokenService.EMAIL_VERIFY, "abc");
        verify(dao).findByHash(UserTokenService.EMAIL_VERIFY, TokenHasher.sha256Hex("abc"));

        assertThat(service.find(UserTokenService.EMAIL_VERIFY, " ")).isNull();
        assertThat(service.find(UserTokenService.EMAIL_VERIFY, null)).isNull();
        verify(dao, never()).findByHash(any(), eq(TokenHasher.sha256Hex(" ")));
    }

    @Test
    @DisplayName("해시는 MySQL SHA2(…,256) 과 같은 소문자 16진수")
    void hashFormat() {
        assertThat(TokenHasher.sha256Hex("abc"))
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        verify(dao, never()).findByHash(anyString(), anyString());
    }
}
