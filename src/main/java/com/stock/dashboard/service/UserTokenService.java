package com.stock.dashboard.service;

import java.time.Duration;
import java.util.Date;
import java.util.UUID;

import org.springframework.stereotype.Service;

import com.stock.dashboard.dao.UserTokenDao;
import com.stock.dashboard.dto.UserTokenDto;
import com.stock.dashboard.security.TokenHasher;

import lombok.RequiredArgsConstructor;

/**
 * 메일 링크 토큰(이메일 인증·비밀번호 재설정). 원문은 메일로만 보내고 DB 에는 SHA-256 해시만 저장한다.
 * DB 가 유출돼도 저장된 값으로는 링크를 만들 수 없다.
 */
@Service
@RequiredArgsConstructor
public class UserTokenService {

    public static final String EMAIL_VERIFY   = "EMAIL_VERIFY";
    public static final String PASSWORD_RESET = "PASSWORD_RESET";
    public static final Duration EMAIL_VERIFY_TTL   = Duration.ofHours(24);
    public static final Duration PASSWORD_RESET_TTL = Duration.ofHours(1);

    private final UserTokenDao userTokenDao;

    /** 새 토큰을 만들어 해시를 저장하고, 메일에 넣을 원문을 돌려준다. 같은 종류의 이전 토큰은 무효가 된다. */
    public String issue(int userId, String tokenType, Duration ttl) {
        String token = UUID.randomUUID().toString();
        userTokenDao.upsert(userId, tokenType, TokenHasher.sha256Hex(token), new Date(System.currentTimeMillis() + ttl.toMillis()));
        return token;
    }

    /** 원문 토큰의 주인과 만료 시각. 없으면 null. */
    public UserTokenDto find(String tokenType, String token) {
        if (token == null || token.isBlank()) return null;
        return userTokenDao.findByHash(tokenType, TokenHasher.sha256Hex(token));
    }

    public void delete(int userId, String tokenType) {
        userTokenDao.delete(userId, tokenType);
    }
}
