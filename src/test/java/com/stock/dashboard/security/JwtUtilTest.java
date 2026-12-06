package com.stock.dashboard.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Date;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;

@DisplayName("JwtUtil 단위 테스트")
class JwtUtilTest {

    private static final String ACCESS_SECRET  = "jwt-access-secret-key-for-testing-only-32chars!!";
    private static final String REFRESH_SECRET = "jwt-refresh-secret-key-for-testing-only-32chars!!";

    private JwtUtil jwtUtil;

    @BeforeEach
    void setUp() {
        jwtUtil = new JwtUtil(ACCESS_SECRET, REFRESH_SECRET);
    }

    @Test
    @DisplayName("Access 토큰 생성 후 이메일/역할이 동일하게 파싱된다")
    void accessToken_roundtrip() {
        String token = jwtUtil.generateAccessToken("user@test.com", "ADMIN");

        assertThat(jwtUtil.parseAccess(token)).isNotNull();
        assertThat(jwtUtil.parseAccess(token).getSubject()).isEqualTo("user@test.com");
        assertThat(jwtUtil.parseAccess(token).get("role", String.class)).isEqualTo("ADMIN");
    }

    @Test
    @DisplayName("Refresh 토큰 생성/검증/이메일 파싱이 일관되게 동작한다")
    void refreshToken_roundtrip() {
        String token = jwtUtil.generateRefreshToken("user@test.com");

        assertThat(jwtUtil.getEmailFromRefresh(token)).isEqualTo("user@test.com");
        assertThat(jwtUtil.getEmailFromRefresh("broken")).isNull();
        assertThat(jwtUtil.getEmailFromRefresh(jwtUtil.generateAccessToken("user@test.com", "USER"))).isNull();
    }

    @Test
    @DisplayName("Verify 토큰은 getEmailFromVerifyToken 으로 이메일을 꺼낸다")
    void verifyToken_roundtrip() {
        String token = jwtUtil.generateVerifyToken("user@test.com");

        assertThat(jwtUtil.getEmailFromVerifyToken(token)).isEqualTo("user@test.com");
    }

    @Test
    @DisplayName("[보안] 소셜 가입 토큰은 소셜 신원을 담고, 액세스·본인인증 토큰과 서로 대신 쓰이지 않는다")
    void socialSignupToken_typeIsolated() {
        String token = jwtUtil.generateSocialSignupToken("KAKAO", "4001", "user@test.com");

        assertThat(jwtUtil.parseSocialSignup(token).getSubject()).isEqualTo("user@test.com");
        assertThat(jwtUtil.parseSocialSignup(token).get(JwtUtil.CLAIM_PROVIDER, String.class)).isEqualTo("KAKAO");
        assertThat(jwtUtil.parseSocialSignup(token).get(JwtUtil.CLAIM_PROVIDER_USER_ID, String.class)).isEqualTo("4001");
        assertThat(jwtUtil.parseAccess(token)).isNull();
        assertThat(jwtUtil.getEmailFromVerifyToken(token)).isNull();
        assertThat(jwtUtil.parseSocialSignup(jwtUtil.generateAccessToken("user@test.com", "USER"))).isNull();
        assertThat(jwtUtil.parseSocialSignup(jwtUtil.generateVerifyToken("user@test.com"))).isNull();
        assertThat(jwtUtil.parseSocialSignup(null)).isNull();
        assertThat(jwtUtil.parseSocialSignup(new JwtUtil("other-access-secret-key-for-testing-only-32chars!", "other-refresh-secret-key-for-testing-only-32chars").generateSocialSignupToken("KAKAO", "4001", "user@test.com"))).isNull();
    }

    @Test
    @DisplayName("refreshKey로 서명된 토큰은 parseAccess 에서 거부된다")
    void accessValidation_rejectsRefreshToken() {
        String refreshToken = jwtUtil.generateRefreshToken("user@test.com");

        assertThat(jwtUtil.parseAccess(refreshToken)).isNull();
    }

    @Test
    @DisplayName("변조된 토큰은 validate 가 false를 반환한다")
    void validate_rejectsTamperedToken() {
        String token = jwtUtil.generateAccessToken("user@test.com", "USER");
        String tampered = token.substring(0, token.length() - 5) + "xxxxx";

        assertThat(jwtUtil.parseAccess(tampered)).isNull();
    }

    @Test
    @DisplayName("만료된 토큰은 validate=false 를 반환한다")
    void validate_rejectsExpiredToken() {
        String expired = Jwts.builder()
                .subject("user@test.com")
                .issuedAt(new Date(System.currentTimeMillis() - 10_000))
                .expiration(new Date(System.currentTimeMillis() - 1_000))
                .signWith(Keys.hmacShaKeyFor(ACCESS_SECRET.getBytes()))
                .compact();

        assertThat(jwtUtil.parseAccess(expired)).isNull();
    }

    @Test
    @DisplayName("parseAccess 는 변조 토큰에 대해 null을 반환한다")
    void parseAccess_returnsNullOnInvalid() {
        assertThat(jwtUtil.parseAccess("not.a.jwt")).isNull();
    }

    @Test
    @DisplayName("getRefreshExpiredAt 은 현재 시각 이후의 Date를 반환한다")
    void getRefreshExpiredAt_isInFuture() {
        Date expiry = jwtUtil.getRefreshExpiredAt();
        assertThat(expiry).isAfter(new Date());
    }

    @Test
    @DisplayName("다른 secret으로 만든 JwtUtil 인스턴스 토큰은 교차 검증에 실패한다")
    void crossInstance_tokensDoNotValidate() {
        JwtUtil other = new JwtUtil(
                "different-access-secret-key-testing-32chars!!!!!!",
                "different-refresh-secret-key-testing-32chars!!!!!");
        String token = other.generateAccessToken("user@test.com", "USER");

        assertThat(jwtUtil.parseAccess(token)).isNull();
    }

    @Test
    @DisplayName("[보안] Access 토큰은 본인인증(verify) 토큰으로 쓸 수 없다")
    void verifyValidation_rejectsAccessToken() {
        String accessToken = jwtUtil.generateAccessToken("user@test.com", "USER");

        assertThat(jwtUtil.getEmailFromVerifyToken(accessToken)).isNull();
    }

    @Test
    @DisplayName("[보안] 본인인증(verify) 토큰은 Access 토큰으로 쓸 수 없다")
    void accessValidation_rejectsVerifyToken() {
        String verifyToken = jwtUtil.generateVerifyToken("user@test.com");

        assertThat(jwtUtil.parseAccess(verifyToken)).isNull();
    }

    @Test
    @DisplayName("[보안] 용도(typ) 표시가 없는 예전 형식 토큰은 Access 검증에서 거부된다")
    void accessValidation_rejectsTokenWithoutType() {
        String legacy = Jwts.builder()
                .subject("user@test.com")
                .claim("role", "ADMIN")
                .expiration(new Date(System.currentTimeMillis() + 60_000))
                .signWith(Keys.hmacShaKeyFor(ACCESS_SECRET.getBytes()))
                .compact();

        assertThat(jwtUtil.parseAccess(legacy)).isNull();
    }
}
