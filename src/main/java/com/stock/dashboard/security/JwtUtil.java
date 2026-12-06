package com.stock.dashboard.security;

import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.UUID;

import javax.crypto.SecretKey;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;

/** JWT 발급·검증. 액세스(1시간)·리프레시(7일)·본인인증(5분)·소셜 가입(10분) 토큰을 만든다. */
@Component
public class JwtUtil {

	private static final long ACCESS_EXPIRATION       = 1000L * 60 * 60;          // 1시간
	private static final long REFRESH_EXPIRATION      = 1000L * 60 * 60 * 24 * 7; // 7일
	private static final long VERIFY_TOKEN_EXPIRATION = 1000L * 60 * 5;           // 5분
	private static final long SOCIAL_SIGNUP_EXPIRATION = 1000L * 60 * 10;         // 10분

	// 같은 키로 서명하는 토큰끼리 서로 대신 쓰이지 않도록 용도를 표시한다.
	private static final String TYPE_CLAIM  = "typ";
	private static final String TYPE_ACCESS = "access";
	private static final String TYPE_VERIFY = "verify";
	private static final String TYPE_SOCIAL_SIGNUP = "social_signup";
	public static final String  CLAIM_PROVIDER = "provider";
	public static final String  CLAIM_PROVIDER_USER_ID = "pid";

	private final SecretKey accessKey;
	private final SecretKey refreshKey;

	public JwtUtil(
			@Value("${jwt.secret.access}")  String accessSecret,
			@Value("${jwt.secret.refresh}") String refreshSecret) {
		this.accessKey  = Keys.hmacShaKeyFor(accessSecret.getBytes(StandardCharsets.UTF_8));
		this.refreshKey = Keys.hmacShaKeyFor(refreshSecret.getBytes(StandardCharsets.UTF_8));
	}

	public String generateAccessToken(String email, String role) {
		return Jwts.builder()
				.subject(email)
				.claim(TYPE_CLAIM, TYPE_ACCESS)
				.claim("role", role)
				.issuedAt(new Date())
				.expiration(new Date(System.currentTimeMillis() + ACCESS_EXPIRATION))
				.signWith(accessKey)
				.compact();
	}

	public String generateRefreshToken(String email) {
		// 같은 초에 다시 발급해도 다른 토큰이 되도록 id(jti)를 넣는다(토큰 교체 때 예전 토큰과 겹치지 않게).
		return Jwts.builder().id(UUID.randomUUID().toString()).subject(email).issuedAt(new Date())
				.expiration(new Date(System.currentTimeMillis() + REFRESH_EXPIRATION)).signWith(refreshKey).compact();
	}

	public String generateVerifyToken(String email) {
		return Jwts.builder()
				.subject(email)
				.claim(TYPE_CLAIM, TYPE_VERIFY)
				.issuedAt(new Date())
				.expiration(new Date(System.currentTimeMillis() + VERIFY_TOKEN_EXPIRATION))
				.signWith(accessKey)
				.compact();
	}

	/** 소셜로 처음 들어온 사람의 가입 토큰(10분). 본인인증을 마칠 때까지 계정 대신 소셜 신원(provider·회원번호·이메일)을 들고 있다. */
	public String generateSocialSignupToken(String provider, String providerUserId, String email) {
		return Jwts.builder()
				.subject(email)
				.claim(TYPE_CLAIM, TYPE_SOCIAL_SIGNUP)
				.claim(CLAIM_PROVIDER, provider)
				.claim(CLAIM_PROVIDER_USER_ID, providerUserId)
				.issuedAt(new Date())
				.expiration(new Date(System.currentTimeMillis() + SOCIAL_SIGNUP_EXPIRATION))
				.signWith(accessKey)
				.compact();
	}

	/** 소셜 가입 토큰(typ=social_signup)의 클레임. 서명·만료·용도가 맞지 않으면 null. */
	public Claims parseSocialSignup(String token) {
		try {
			return parse(token, accessKey, TYPE_SOCIAL_SIGNUP);
		} catch (JwtException | IllegalArgumentException e) {
			return null;
		}
	}

	/**
	 * 액세스 토큰을 한 번만 검사·해석한다. 서명·만료·용도(typ)가 맞지 않으면 null.
	 * 검사와 값 꺼내기를 따로 하면 그 사이에 만료돼 예외가 필터 밖으로 나갔다.
	 */
	public Claims parseAccess(String token) {
		try {
			return parse(token, accessKey, TYPE_ACCESS);
		} catch (JwtException | IllegalArgumentException e) {
			return null;
		}
	}

	/** 서명은 맞고 만료만 된 액세스 토큰인지. 401 응답에서 "로그인 필요"와 "로그인 만료" 문구를 고르는 데만 쓴다. */
	public boolean isExpiredAccess(String token) {
		try {
			parse(token, accessKey, TYPE_ACCESS);
			return false;
		} catch (ExpiredJwtException e) {
			// 서명 검사 뒤에 만료를 보므로 여기까지 왔으면 우리 키로 서명된 토큰이다.
			return TYPE_ACCESS.equals(e.getClaims().get(TYPE_CLAIM, String.class));
		} catch (JwtException | IllegalArgumentException e) {
			return false;
		}
	}

	/** 리프레시 토큰의 이메일. 서명·만료가 맞지 않으면 null(검사와 꺼내기를 한 번에 해, 그 사이 만료로 500 이 나지 않게). */
	public String getEmailFromRefresh(String token) {
		return subjectOrNull(token, refreshKey, null);
	}

	/** 본인인증 토큰(typ=verify)의 이메일. 맞지 않으면 null. */
	public String getEmailFromVerifyToken(String token) {
		return subjectOrNull(token, accessKey, TYPE_VERIFY);
	}

	public Date getRefreshExpiredAt() {
		return new Date(System.currentTimeMillis() + REFRESH_EXPIRATION);
	}

	public String stripBearer(String header) {
		return header != null && header.startsWith("Bearer ") ? header.substring(7) : header;
	}

	/** 서명·만료를 검사하고, expectedType 이 있으면 typ 클레임까지 일치해야 통과한다. */
	private Claims parse(String token, SecretKey key, String expectedType) {
		Claims claims = Jwts.parser().verifyWith(key).build().parseSignedClaims(token).getPayload();
		if (expectedType != null && !expectedType.equals(claims.get(TYPE_CLAIM, String.class))) {
			throw new JwtException("토큰 용도가 올바르지 않습니다.");
		}
		return claims;
	}

	private String subjectOrNull(String token, SecretKey key, String expectedType) {
		try {
			return parse(token, key, expectedType).getSubject();
		} catch (JwtException | IllegalArgumentException e) {
			return null;
		}
	}
}
