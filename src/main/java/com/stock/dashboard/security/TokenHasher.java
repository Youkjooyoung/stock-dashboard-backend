package com.stock.dashboard.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** 메일 링크 토큰을 DB 에 저장할 때 쓰는 SHA-256 해시. MySQL SHA2(token, 256) 과 같은 소문자 16진수 64자를 돌려준다. */
public final class TokenHasher {

    private TokenHasher() {}

    public static String sha256Hex(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 을 쓸 수 없습니다.", e);
        }
    }
}
