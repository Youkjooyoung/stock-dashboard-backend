package com.stock.dashboard.controller;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.stock.dashboard.dto.UserLoginRequest;
import com.stock.dashboard.dto.UserSignupRequest;
import com.stock.dashboard.exception.BusinessException;
import com.stock.dashboard.service.AuthService;
import com.stock.dashboard.service.IdentityService;
import com.stock.dashboard.service.OAuthLinkStateStore;
import com.stock.dashboard.service.SocialLoginService;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;

/**
 * 로그인 전(또는 로그인 직후)에 쓰는 인증 API: 가입, 로그인, 토큰 갱신, 비밀번호 찾기, 본인인증, 소셜 로그인·연동.
 * 대부분 SecurityConfig 에서 permitAll 이다. /link/**, /verify-identity 는 로그인이 필요하다.
 */
@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

    @Value("${kakao.client-id}")     private String kakaoClientId;
    @Value("${kakao.redirect-uri}")  private String kakaoRedirectUri;
    @Value("${google.client-id}")    private String googleClientId;
    @Value("${google.redirect-uri}") private String googleRedirectUri;
    @Value("${naver-login.client-id}")    private String naverClientId;
    @Value("${naver-login.redirect-uri}") private String naverRedirectUri;
    @Value("${app.base.url}")        private String appBaseUrl;

    private final AuthService         authService;
    private final IdentityService     identityService;
    private final SocialLoginService  socialLoginService;
    private final OAuthLinkStateStore linkStateStore;

    @PostMapping("/certify")
    public ResponseEntity<Map<String, Object>> certify(@RequestBody Map<String, String> body) throws Exception {
        return ResponseEntity.ok(identityService.verifyCertification(body.get("impUid")));
    }

    @PostMapping("/forgot-password")
    public ResponseEntity<Map<String, String>> forgotPassword(@RequestBody Map<String, String> body) throws Exception {
        authService.forgotPassword(body.get("email"));
        // 가입 여부를 알려주지 않도록 항상 같은 응답을 준다.
        return ResponseEntity.ok(Map.of("message", "가입된 이메일이면 비밀번호 재설정 메일을 보냈습니다."));
    }

    @PostMapping("/reset-password")
    public ResponseEntity<Map<String, String>> resetPassword(@RequestBody Map<String, String> body) {
        authService.resetPassword(body.get("token"), body.get("password"));
        return ResponseEntity.ok(Map.of("message", "비밀번호를 바꿨습니다."));
    }

    @PostMapping("/check-email")
    public ResponseEntity<Map<String, Boolean>> checkEmail(@RequestBody Map<String, String> body) {
        return ResponseEntity.ok(Map.of("exists", authService.checkEmailExists(body.get("email"))));
    }

    // ── 소셜 로그인 ─────────────────────────────────────────────
    // 1) /{provider}/login?state=… : 카카오·구글·네이버 로그인 화면으로 보낸다. state 는 프론트가 만들어 sessionStorage 에 둔 값이다.
    // 2) 카카오·구글·네이버가 redirect-uri(프론트 /oauth/kakao 등)로 code·state 를 돌려준다.
    // 3) 프론트가 state 가 자기가 만든 값과 같은지 확인한 뒤 POST /{provider}/exchange 로 code 를 보내 토큰을 JSON 으로 받는다.
    //    남이 발급받은 code 를 심는 로그인 CSRF 는 피해자 브라우저에 그 state 가 없어서 막히고,
    //    exchange 를 직접 부르는 것은 JSON POST 라 다른 사이트에서는 CORS preflight 에 걸린다.

    // 프론트가 만드는 state 형식(영문·숫자·-·_ 16~64자). 주소에 그대로 붙이므로 다른 문자는 받지 않는다.
    private static final Pattern OAUTH_STATE_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{16,64}$");

    @GetMapping("/google/login")
    public void googleLogin(@RequestParam String state, HttpServletResponse response) throws Exception {
        response.sendRedirect(String.format(
            "https://accounts.google.com/o/oauth2/v2/auth?client_id=%s&redirect_uri=%s&response_type=code&scope=openid%%20email%%20profile",
            googleClientId, googleRedirectUri
        ) + stateParam(state));
    }

    /**
     * 소셜 계정 연동 시작. 로그인한 사용자에게만 일회용 state 를 발급하고 이동할 URL 을 돌려준다.
     * (/api/auth/link/** 는 SecurityConfig 의 permitAll 목록에 없으므로 인증이 필요하다.)
     */
    @PostMapping("/link/{provider}/start")
    public ResponseEntity<Map<String, String>> startSocialLink(
            @AuthenticationPrincipal String email,
            @PathVariable String provider) {
        String normalized = provider.toUpperCase();
        String redirectUri = URLEncoder.encode(appBaseUrl + "/oauth/link", StandardCharsets.UTF_8);
        String authorizeUrl = switch (normalized) {
            case "GOOGLE" -> "https://accounts.google.com/o/oauth2/v2/auth?client_id=" + googleClientId
                    + "&redirect_uri=" + redirectUri + "&response_type=code&scope=openid%20email%20profile";
            case "KAKAO"  -> "https://kauth.kakao.com/oauth/authorize?client_id=" + kakaoClientId
                    + "&redirect_uri=" + redirectUri + "&response_type=code";
            case "NAVER"  -> "https://nid.naver.com/oauth2.0/authorize?client_id=" + naverClientId
                    + "&redirect_uri=" + redirectUri + "&response_type=code";
            default -> throw new BusinessException("지원하지 않는 소셜 서비스입니다.");
        };
        socialLoginService.checkLinkAllowed(email);
        String state = linkStateStore.issue(email, normalized);
        return ResponseEntity.ok(Map.of("url", authorizeUrl + "&state=" + state));
    }

    /** 소셜 서비스에서 돌아온 code/state 로 연동을 마친다. state 를 발급받은 사용자 본인만 완료할 수 있다. */
    @PostMapping("/link/callback")
    public ResponseEntity<Map<String, Object>> completeSocialLink(
            @AuthenticationPrincipal String email,
            @RequestBody Map<String, String> body) throws Exception {
        OAuthLinkStateStore.LinkRequest request = linkStateStore.consume(body.get("state"));
        if (request == null || !request.email().equals(email)) {
            throw new BusinessException("연동 요청이 만료되었거나 올바르지 않습니다. 다시 시도해 주십시오.");
        }
        socialLoginService.linkSocial(request.email(), request.provider(), body.get("code"), body.get("state"));
        return ResponseEntity.ok(Map.of("success", true, "provider", request.provider().toLowerCase()));
    }

    // POST + JSON 본문만 받는다. GET 이면 다른 사이트가 링크 하나로 피해자 브라우저에 공격자 계정의 리프레시 쿠키를 심을 수 있었다.
    @PostMapping("/kakao/exchange")
    public ResponseEntity<Map<String, Object>> kakaoExchange(@RequestBody Map<String, String> body) throws Exception {
        return withRefreshCookie(socialLoginService.kakaoLogin(body.get("code")));
    }

    @PostMapping("/google/exchange")
    public ResponseEntity<Map<String, Object>> googleExchange(@RequestBody Map<String, String> body) throws Exception {
        return withRefreshCookie(socialLoginService.googleLogin(body.get("code")));
    }

    // 네이버는 토큰 교환에도 state 가 필요하다. 프론트가 자기 state 와 같은지 확인한 뒤 code 와 함께 보낸다.
    @PostMapping("/naver/exchange")
    public ResponseEntity<Map<String, Object>> naverExchange(@RequestBody Map<String, String> body) throws Exception {
        return withRefreshCookie(socialLoginService.naverLogin(body.get("code"), body.get("state")));
    }

    /**
     * 소셜 첫 가입. exchange 가 signupRequired 와 함께 준 signupToken(10분)과 본인인증 impUid, 닉네임을 받는다.
     * 성공이면 exchange 로그인과 같은 응답(리프레시 쿠키), 같은 사람의 기존 회원이 있으면 existingMember 안내만 준다.
     */
    @PostMapping("/social/signup")
    public ResponseEntity<Map<String, Object>> socialSignup(@RequestBody Map<String, String> body) throws Exception {
        return withRefreshCookie(socialLoginService.socialSignup(body.get("signupToken"), body.get("impUid"), body.get("nickname")));
    }

    @GetMapping("/kakao/login")
    public void kakaoLogin(@RequestParam String state, HttpServletResponse response) throws Exception {
        response.sendRedirect(String.format(
            "https://kauth.kakao.com/oauth/authorize?client_id=%s&redirect_uri=%s&response_type=code",
            kakaoClientId, kakaoRedirectUri
        ) + stateParam(state));
    }

    @GetMapping("/naver/login")
    public void naverLogin(@RequestParam String state, HttpServletResponse response) throws Exception {
        response.sendRedirect("https://nid.naver.com/oauth2.0/authorize?response_type=code&client_id=" + naverClientId
            + "&redirect_uri=" + URLEncoder.encode(naverRedirectUri, StandardCharsets.UTF_8) + stateParam(state));
    }

    // state 는 프론트가 만들고 콜백에서 검사한다(로그인 CSRF 방지). 서버는 형식만 확인해 그대로 넘긴다.
    private static String stateParam(String state) {
        if (!OAUTH_STATE_PATTERN.matcher(state).matches()) throw new BusinessException("잘못된 로그인 요청입니다.");
        return "&state=" + state;
    }

    @PostMapping("/login")
    public ResponseEntity<Map<String, Object>> login(@RequestBody UserLoginRequest req, HttpServletRequest http) {
        Map<String, String> tokens = authService.login(req, clientIp(http));
        Map<String, Object> res = new HashMap<>(tokens);
        // 계정 복구로 임시 비밀번호를 받은 사용자는 프론트가 비밀번호 변경 화면으로 보낸다(문자 "Y" 대신 true 로 응답).
        if ("Y".equals(tokens.get("forcePwChange"))) {
            res.put("forcePwChange", true);
        }
        return withRefreshCookie(res);
    }

    @PostMapping("/logout")
    public ResponseEntity<String> logout(
            @CookieValue(name = REFRESH_COOKIE, required = false) String cookieToken) {
        authService.logout(cookieToken);
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, refreshCookie("", Duration.ZERO).toString())
                .body("로그아웃 완료");
    }

    @PostMapping("/refresh")
    public ResponseEntity<Map<String, Object>> refresh(
            @CookieValue(name = REFRESH_COOKIE, required = false) String cookieToken) {
        return withRefreshCookie(authService.refresh(cookieToken));
    }

    // ── 리프레시 토큰은 HttpOnly 쿠키로만 주고받는다 ─────────────────────────
    // 자바스크립트가 읽을 수 없어 XSS 가 나도 빼갈 수 없다. Path 를 /api/auth 로 좁혀 갱신·로그아웃 요청에만 실린다.
    // SameSite=Strict 라 다른 사이트에서 이 쿠키로 갱신을 요청할 수 없다(jyyouk.store → api.jyyouk.store 는 같은 사이트).
    static final String   REFRESH_COOKIE     = "refresh_token";
    private static final Duration REFRESH_COOKIE_AGE = Duration.ofDays(7);   // JwtUtil 리프레시 토큰 만료와 같다

    private static ResponseCookie refreshCookie(String value, Duration maxAge) {
        return ResponseCookie.from(REFRESH_COOKIE, value)
                .httpOnly(true).secure(true).sameSite("Strict").path("/api/auth").maxAge(maxAge).build();
    }

    // 응답 본문에서 refreshToken 을 빼고 쿠키로 보낸다.
    private static ResponseEntity<Map<String, Object>> withRefreshCookie(Map<String, ?> tokens) {
        Map<String, Object> body = new HashMap<>(tokens);
        Object refreshToken = body.remove("refreshToken");
        ResponseEntity.BodyBuilder res = ResponseEntity.ok();
        if (refreshToken != null) {
            res.header(HttpHeaders.SET_COOKIE, refreshCookie(refreshToken.toString(), REFRESH_COOKIE_AGE).toString());
        }
        return res.body(body);
    }

    @PostMapping("/resend-verify")
    public ResponseEntity<Map<String, String>> resendVerify(@RequestBody Map<String, String> body) throws Exception {
        authService.resendVerifyEmail(body.get("email"));
        return ResponseEntity.ok(Map.of("message", "인증 메일을 다시 보냈습니다."));
    }

    @PostMapping("/signup")
    public ResponseEntity<Map<String, String>> signup(@RequestBody UserSignupRequest dto) throws Exception {
        authService.signup(dto);
        return ResponseEntity.ok(Map.of("message", "이메일 인증 메일을 보냈습니다."));
    }

    @GetMapping("/verify-email")
    public ResponseEntity<Map<String, String>> verifyEmail(@RequestParam String token) {
        boolean result = authService.verifyEmail(token);
        if (!result) return ResponseEntity.badRequest().body(Map.of("message", "인증 링크가 올바르지 않거나 만료되었습니다."));
        return ResponseEntity.ok(Map.of("message", "이메일 인증을 마쳤습니다."));
    }

    @PostMapping("/verify-identity")
    public ResponseEntity<Map<String, String>> verifyIdentity(
            @AuthenticationPrincipal String email,
            @RequestBody Map<String, String> body) {
        return ResponseEntity.ok(identityService.verifyIdentityForAction(email, body.get("impUid")));
    }

    @PostMapping("/recover-account")
    public ResponseEntity<Map<String, String>> recoverAccount(@RequestBody Map<String, String> body) {
        return ResponseEntity.ok(identityService.recoverAccount(body.get("email"), body.get("impUid")));
    }

    @PostMapping("/check-deleted")
    public ResponseEntity<Map<String, Object>> checkDeleted(@RequestBody Map<String, String> body) {
        return ResponseEntity.ok(identityService.checkDeletedAccount(body.get("email")));
    }

    // nginx 가 넣는 X-Real-IP(실제 접속 IP). 앱 포트(8443)는 밖에서 닫혀 있어 nginx 를 거친 요청만 온다.
    static String clientIp(HttpServletRequest http) {
        String ip = http.getHeader("X-Real-IP");
        return ip != null && !ip.isBlank() ? ip.trim() : http.getRemoteAddr();
    }
}
