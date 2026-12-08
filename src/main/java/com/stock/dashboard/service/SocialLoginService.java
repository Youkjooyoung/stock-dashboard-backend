package com.stock.dashboard.service;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.stock.dashboard.config.HttpClientConfig;
import com.stock.dashboard.dao.UserDao;
import com.stock.dashboard.dao.UserSocialDao;
import com.stock.dashboard.dto.UserDto;
import com.stock.dashboard.dto.UserIdentityResultDto;
import com.stock.dashboard.dto.UserSocialDto;
import com.stock.dashboard.exception.BusinessException;
import com.stock.dashboard.security.JwtUtil;
import com.stock.dashboard.validation.InputValidator;

import io.jsonwebtoken.Claims;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/** 카카오·구글·네이버 로그인과 로그인한 계정에 소셜 계정 연동. */
@Slf4j
@Service
@RequiredArgsConstructor
public class SocialLoginService {

    private final AuthService           authService;
    private final UserDao               userDao;
    private final UserService           userService;
    private final UserSocialDao         userSocialDao;
    private final HttpClient            httpClient;
    private final PlatformTransactionManager txManager;
    private final IdentityService       identityService;
    private final InputValidator        validator;
    private final JwtUtil               jwtUtil;
    private final PortoneService        portoneService;
    private final ObjectMapper          objectMapper = new ObjectMapper();
    private final BCryptPasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    @Value("${app.base.url}")          private String appBaseUrl;
    @Value("${kakao.client-id}")       private String kakaoClientId;
    @Value("${kakao.client-secret}")   private String kakaoClientSecret;
    @Value("${kakao.redirect-uri}")    private String kakaoRedirectUri;
    @Value("${google.client-id}")      private String googleClientId;
    @Value("${google.client-secret}")  private String googleClientSecret;
    @Value("${google.redirect-uri}")   private String googleRedirectUri;
    @Value("${naver-login.client-id}")     private String naverClientId;
    @Value("${naver-login.client-secret}") private String naverClientSecret;
    @Value("${naver-login.redirect-uri}")  private String naverRedirectUri;

    public Map<String, Object> kakaoLogin(String code) throws Exception {
        JsonNode info   = fetchKakaoUser(code, kakaoRedirectUri);
        String nickname = info.path("properties").path("nickname").asText("");
        if (nickname.isEmpty()) nickname = "카카오 사용자";
        return handleSocialLogin("KAKAO", kakaoEmail(info), info.path("id").asText(), nickname);
    }

    public Map<String, Object> googleLogin(String code) throws Exception {
        JsonNode info   = fetchGoogleUser(code, googleRedirectUri);
        String nickname = info.path("name").asText("");
        if (nickname.isEmpty()) nickname = "구글 사용자";
        return handleSocialLogin("GOOGLE", googleEmail(info), info.path("id").asText(), nickname);
    }

    public Map<String, Object> naverLogin(String code, String state) throws Exception {
        JsonNode info   = fetchNaverUser(code, state, naverRedirectUri);
        String nickname = info.path("nickname").asText("");
        if (nickname.isEmpty()) nickname = "네이버 사용자";
        return handleSocialLogin("NAVER", naverEmail(info), info.path("id").asText(), nickname);
    }

    /**
     * 소셜 로그인 공통 처리.
     * 1) 이 소셜 계정(회원번호 providerUserId)이 기존 회원에게 연동돼 있으면 그 회원으로 로그인한다.
     *    이메일만으로 찾으면 이메일 동의·변경 뒤에 연동을 못 찾아 빈 새 계정이 생겼다.
     * 2) 아니면 소셜 이메일로 회원을 찾아 연동한다(processSocialLogin).
     * 3) 그 이메일의 회원도 없으면 계정을 만들지 않고 가입 토큰을 준다(signupRequired). 본인인증을 마치면 socialSignup 이 만든다.
     */
    Map<String, Object> handleSocialLogin(String provider, String email, String providerUserId, String nickname) {
        UserSocialDto linked = userSocialDao.selectByProviderAndUserId(provider, providerUserId);
        if (linked == null) {
            // V12 이전에 이메일로 연동된 행은 회원번호가 비어 있다. 이메일로 찾고 회원번호를 채운다.
            UserSocialDto byEmail = userSocialDao.selectByProviderAndEmail(provider, email);
            if (byEmail != null && byEmail.getProviderUserId() == null) {
                userSocialDao.fillProviderUserId(byEmail.getUserId(), provider, providerUserId);
                linked = byEmail;
            }
        }
        if (linked != null) {
            // 탈퇴 회원도 조회한다. 회원이 파기되면 USER_SOCIAL 은 CASCADE 로 함께 지워진다.
            UserDto linkedUser = userDao.findByIdIncludeDeleted(linked.getUserId());
            checkSocialLoginAllowed(linkedUser);
            return withNickname(authService.issueTokens(linkedUser), nickname);
        }
        return processSocialLogin(provider, email, providerUserId, nickname);
    }

    /** 연동 분기와 이메일 분기 모두에서 쓰는 검사: 탈퇴, 관리자, 잠금. */
    private void checkSocialLoginAllowed(UserDto user) {
        // 복구는 회원가입 화면에서 이메일+본인인증으로 한다. 대체 이메일은 본인도 모르므로 알려 준다(이 소셜 계정의 주인에게만 보인다).
        // 복구 기간이 지났으면 복구 안내 대신 만료를 알린다(복구 화면으로 보내도 "기간 만료"로 막혔다).
        if (user.getDeletedAt() != null && !IdentityService.isWithinRecoveryPeriod(user))
            throw new BusinessException(HttpStatus.FORBIDDEN,
                    "복구 기간(2주)이 지난 탈퇴 계정입니다. 개인정보 파기(매일 새벽 4시)가 끝나면 다시 가입할 수 있습니다.");
        if (user.getDeletedAt() != null)
            throw new BusinessException(HttpStatus.FORBIDDEN,
                    "탈퇴 처리된 계정입니다. 회원가입 화면에서 " + user.getEmail() + " 으로 본인인증한 뒤 계정을 복구해 주십시오.");
        if ("ADMIN".equals(user.getRole()))
            throw new BusinessException(HttpStatus.FORBIDDEN, "관리자 계정은 소셜 로그인을 쓸 수 없습니다.");
        authService.ensureNotLocked(user);
    }

    /** 소셜 연동을 시작해도 되는 계정인지 확인한다. 관리자 계정은 소셜 로그인으로 들어오지 못하게 연동을 막는다. */
    public void checkLinkAllowed(String email) {
        if ("ADMIN".equals(userService.getUser(email).getRole()))
            throw new BusinessException(HttpStatus.FORBIDDEN, "관리자 계정은 소셜 계정을 연동할 수 없습니다.");
    }

    /** 로그인한 사용자(email)에게 소셜 계정을 연결한다. email 은 서버가 발급한 state 에서 꺼낸 값이다. */
    public void linkSocial(String email, String provider, String code, String state) throws Exception {
        UserDto user = userService.getUser(email);
        String linkRedirectUri = appBaseUrl + "/oauth/link";
        JsonNode info = switch (provider) {
            case "GOOGLE" -> fetchGoogleUser(code, linkRedirectUri);
            case "KAKAO"  -> fetchKakaoUser(code, linkRedirectUri);
            case "NAVER"  -> fetchNaverUser(code, state, linkRedirectUri);
            default -> throw new BusinessException("지원하지 않는 소셜 서비스입니다.");
        };
        String providerEmail = switch (provider) {
            case "GOOGLE" -> googleEmail(info);
            case "NAVER"  -> naverEmail(info);
            default       -> kakaoEmail(info);
        };
        String providerUserId = info.path("id").asText();

        // 이미 같은 서비스(카카오/구글)가 연동돼 있으면 아무것도 하지 않는다.
        if (userSocialDao.checkSocialLink(user.getUserId(), provider) > 0) {
            return;
        }
        UserSocialDto owner = userSocialDao.selectByProviderAndUserId(provider, providerUserId);
        if (owner == null) owner = userSocialDao.selectByProviderAndEmail(provider, providerEmail);
        if (owner != null && owner.getUserId() != user.getUserId()) {
            throw new BusinessException(HttpStatus.CONFLICT, "이미 다른 계정에 연동된 소셜 계정입니다.");
        }

        UserSocialDto dto = new UserSocialDto();
        dto.setUserId(user.getUserId());
        dto.setProvider(provider);
        dto.setProviderUserId(providerUserId);
        dto.setProviderEmail(providerEmail);
        userSocialDao.insertSocial(dto);
    }

    // 소셜 로그인 2단계: 인가 code → 소셜 서비스의 액세스 토큰 → 사용자 정보(JSON)
    private JsonNode fetchKakaoUser(String code, String redirectUri) throws Exception {
        requireCode(code);
        String tokenBody = formBody(Map.of(
            "grant_type", "authorization_code", "client_id", kakaoClientId,
            "client_secret", kakaoClientSecret, "redirect_uri", redirectUri, "code", code));
        try {
            String kakaoToken = fetchAccessToken("카카오", "https://kauth.kakao.com/oauth/token", tokenBody);
            return fetchUserInfo("카카오", "https://kapi.kakao.com/v2/user/me", kakaoToken);
        } catch (IOException e) {
            throw providerDown("카카오", e);
        }
    }

    private JsonNode fetchGoogleUser(String code, String redirectUri) throws Exception {
        requireCode(code);
        String tokenBody = formBody(Map.of(
            "grant_type", "authorization_code", "client_id", googleClientId,
            "client_secret", googleClientSecret, "redirect_uri", redirectUri, "code", code));
        try {
            String googleToken = fetchAccessToken("구글", "https://oauth2.googleapis.com/token", tokenBody);
            return fetchUserInfo("구글", "https://www.googleapis.com/oauth2/v2/userinfo", googleToken);
        } catch (IOException e) {
            throw providerDown("구글", e);
        }
    }

    /** 네이버는 토큰 요청에도 로그인 요청 때 보낸 state 를 받고, 사용자 정보를 response 안에 담아 준다. */
    private JsonNode fetchNaverUser(String code, String state, String redirectUri) throws Exception {
        requireCode(code);
        requireCode(state);
        String tokenBody = formBody(Map.of(
            "grant_type", "authorization_code", "client_id", naverClientId, "client_secret", naverClientSecret,
            "redirect_uri", redirectUri, "code", code, "state", state));
        try {
            String naverToken = fetchAccessToken("네이버", "https://nid.naver.com/oauth2.0/token", tokenBody);
            JsonNode body = fetchUserInfo("네이버", "https://openapi.naver.com/v1/nid/me", naverToken);
            // 네이버는 실패도 HTTP 200 에 resultcode 로 알려 줄 수 있다. "00" 만 성공이다.
            if (!"00".equals(body.path("resultcode").asText())) {
                log.warn("[소셜로그인] 네이버 사용자 정보 조회 실패: resultcode={}", body.path("resultcode").asText());
                throw new BusinessException(HttpStatus.BAD_GATEWAY, "네이버 로그인을 확인하지 못했습니다. 다시 로그인해 주십시오.");
            }
            return body.path("response");
        } catch (IOException e) {
            throw providerDown("네이버", e);
        }
    }

    /**
     * 카카오가 "인증된 이메일"이라고 확인한 경우에만 그 이메일을 쓴다.
     * 인증되지 않은 이메일을 믿으면, 남의 이메일을 적어 둔 카카오 계정으로 그 사람 계정에 로그인할 수 있다.
     */
    private String kakaoEmail(JsonNode info) {
        String id = info.path("id").asText("");
        if (id.isEmpty()) throw new BusinessException(HttpStatus.BAD_GATEWAY, "카카오 사용자 정보를 확인하지 못했습니다. 다시 로그인해 주십시오.");
        JsonNode account = info.path("kakao_account");
        String email = account.path("email").asText("");
        boolean verified = account.path("is_email_verified").asBoolean(false)
                && account.path("is_email_valid").asBoolean(true);
        return verified && !email.isEmpty() ? email : "kakao_" + id + "@kakao.com";
    }

    private String googleEmail(JsonNode info) {
        String id = info.path("id").asText("");
        if (id.isEmpty()) throw new BusinessException(HttpStatus.BAD_GATEWAY, "구글 사용자 정보를 확인하지 못했습니다. 다시 로그인해 주십시오.");
        String email = info.path("email").asText("");
        boolean verified = info.path("verified_email").asBoolean(false);
        return verified && !email.isEmpty() ? email : "google_" + id + "@google.com";
    }

    /**
     * 네이버는 이메일 인증 여부를 알려 주지 않는다. 네이버 메일 주소(@naver.com)는 그 네이버 계정의 메일함이라 믿고,
     * 사용자가 바꿔 둔 외부 메일은 남의 주소일 수 있어 대체 주소를 쓴다(2026-12-08 결정, AGENTS.md 보안 규칙의 예외).
     */
    private String naverEmail(JsonNode info) {
        String id = info.path("id").asText("");
        if (id.isEmpty()) throw new BusinessException(HttpStatus.BAD_GATEWAY, "네이버 사용자 정보를 확인하지 못했습니다. 다시 로그인해 주십시오.");
        String email = info.path("email").asText("");
        return email.matches("(?i)[^@\\s]+@naver\\.com") ? email : "naver_" + id + "@naver.com";
    }

    // 연결 실패·시간 초과·JSON 이 아닌 응답(IOException)은 500 이 아니라 502 로, 원인은 클래스 이름만 로그에 남긴다.
    private static BusinessException providerDown(String label, IOException e) {
        log.warn("[소셜로그인] {} 호출 실패: {}", label, e.getClass().getSimpleName());
        return new BusinessException(HttpStatus.BAD_GATEWAY, label + " 로그인 서버에 연결하지 못했습니다. 잠시 후 다시 시도해 주십시오.");
    }

    private String fetchAccessToken(String label, String url, String body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(HttpClientConfig.REQUEST_TIMEOUT)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        HttpResponse<String> res = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

        JsonNode node = objectMapper.readTree(res.body());
        if (!node.has("access_token")) {
            log.warn("[소셜로그인] 토큰 교환 실패: url={}, status={}", url, res.statusCode());
            throw new BusinessException(HttpStatus.BAD_GATEWAY, label + " 로그인을 확인하지 못했습니다. 다시 로그인해 주십시오.");
        }
        return node.get("access_token").asText();
    }

    private JsonNode fetchUserInfo(String label, String url, String accessToken) throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(HttpClientConfig.REQUEST_TIMEOUT)
                .header("Authorization", "Bearer " + accessToken)
                .GET().build();
        HttpResponse<String> res = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() != 200) {
            log.warn("[소셜로그인] 사용자 정보 조회 실패: url={}, status={}", url, res.statusCode());
            throw new BusinessException(HttpStatus.BAD_GATEWAY, label + " 로그인 서버에 연결하지 못했습니다. 잠시 후 다시 시도해 주십시오.");
        }
        return objectMapper.readTree(res.body());
    }

    private static String formBody(Map<String, String> params) {
        StringBuilder sb = new StringBuilder();
        params.forEach((k, v) -> {
            if (sb.length() > 0) sb.append('&');
            sb.append(URLEncoder.encode(k, StandardCharsets.UTF_8)).append('=')
              .append(URLEncoder.encode(v != null ? v : "", StandardCharsets.UTF_8));
        });
        return sb.toString();
    }

    // 소셜 이메일로 회원을 찾아 이 소셜 계정을 연동해 두어, 계정 설정에 연동됨으로 보이게 한다. 탈퇴한 계정은 복구 전까지 로그인할 수 없다.
    // 연동 기록·토큰 저장을 한 트랜잭션으로 묶는다.
    // 소셜 서버 호출은 이 앞에서 끝나므로, 트랜잭션이 외부 응답을 기다리며 DB 연결을 잡지 않는다.
    // 로그인 없이 부르는 교환 API 라, code 없이 오면 Map.of 의 NPE 로 500 과 스택 로그가 남았다.
    private static void requireCode(String code) {
        if (code == null || code.isBlank()) throw new BusinessException("소셜 인증 정보가 없습니다. 다시 시도해 주십시오.");
    }

    private Map<String, Object> processSocialLogin(String provider, String email, String providerUserId, String nickname) {
        return new TransactionTemplate(txManager).execute(status -> linkAndIssue(provider, email, providerUserId, nickname));
    }

    private Map<String, Object> linkAndIssue(String provider, String email, String providerUserId, String nickname) {
        UserDto user = userDao.findByEmailIncludeDeleted(email);
        // 처음 온 사람은 여기서 계정을 만들지 않는다. 만 14세 미만의 개인정보를 저장하지 않도록 본인인증 뒤 socialSignup 에서 만든다.
        if (user == null) {
            Map<String, Object> res = new HashMap<>();
            res.put("signupRequired", true);
            res.put("signupToken", jwtUtil.generateSocialSignupToken(provider, providerUserId, email));
            res.put("provider", provider);
            res.put("suggestedNickname", nickname);
            return res;
        }
        checkSocialLoginAllowed(user);
        // 남이 이 이메일로 먼저 가입해 둔 미인증 계정에 연동되지 않게 한다(계정 선점).
        // 이메일 가입은 본인인증 때문에 NAME 이 있고, 예전 소셜 가입은 NAME 없이 'N' 으로 만들어졌으므로 기존 소셜 회원은 막지 않는다.
        if (!"Y".equals(user.getEmailVerified()) && user.getName() != null && !user.getName().isBlank())
            throw new BusinessException(HttpStatus.FORBIDDEN, "이메일 인증을 먼저 마친 뒤 소셜 로그인을 이용해 주십시오.");

        // 같은 서비스의 다른 소셜 계정이 이미 연동돼 있으면 건너뛴다.
        if (userSocialDao.checkSocialLink(user.getUserId(), provider) == 0)
            insertLink(user.getUserId(), provider, providerUserId, email);

        return withNickname(authService.issueTokens(user), nickname);
    }

    /**
     * 소셜 첫 가입 마무리: exchange 가 준 가입 토큰 + 본인인증(impUid) + 닉네임으로 계정을 만들고 로그인시킨다.
     * 만 14세 미만이면 아무것도 저장하지 않는다(403). 같은 이름·휴대폰의 회원이 있으면 만들지 않고 그 계정을 알려 준다.
     * PortOne 조회는 트랜잭션 밖에서 하고, 회원·본인인증 사용 기록·연동·토큰 저장은 한 트랜잭션이다.
     */
    public Map<String, Object> socialSignup(String signupToken, String impUid, String nickname) throws Exception {
        Claims claims = jwtUtil.parseSocialSignup(signupToken);
        if (claims == null)
            throw new BusinessException(HttpStatus.GONE, "가입 시간이 지났습니다. 소셜 로그인을 다시 해 주십시오.");
        validator.validateNickname(nickname);

        Map<String, String> cert = portoneService.getCertification(impUid);
        IdentityService.requireSignupAge(cert.get("birth"));
        String name  = cert.get("name");
        String phone = IdentityService.normalizePhone(cert.get("phone"));

        UserIdentityResultDto found = userDao.findActiveMemberByIdentity(name, phone);
        if (found != null) {
            Map<String, Object> res = new HashMap<>();
            res.put("existingMember", true);
            res.put("existingProvider", found.getProvider() != null ? found.getProvider() : "EMAIL");
            res.put("existingMaskedEmail", IdentityService.maskEmail(found.getEmail()));
            return res;
        }

        String provider       = claims.get(JwtUtil.CLAIM_PROVIDER, String.class);
        String providerUserId = claims.get(JwtUtil.CLAIM_PROVIDER_USER_ID, String.class);
        String email          = claims.getSubject();
        return new TransactionTemplate(txManager).execute(status -> {
            // 가입 토큰은 10분 동안 여러 번 쓸 수 있다. 두 번 누르거나 그사이 같은 이메일로 가입했으면 만들지 않는다.
            if (userSocialDao.selectByProviderAndUserId(provider, providerUserId) != null
                    || userDao.findByEmailIncludeDeleted(email) != null)
                throw new BusinessException(HttpStatus.CONFLICT, "이미 가입된 계정입니다. 소셜 로그인을 다시 해 주십시오.");
            if (userDao.checkNicknameExists(nickname) > 0)
                throw new BusinessException(HttpStatus.CONFLICT, "이미 사용 중인 닉네임입니다.");

            // 소셜 회원은 비밀번호로 로그인하지 않는다. 그래도 컬럼이 비지 않도록 추측할 수 없는 값을 넣는다(UUID v4 는 SecureRandom).
            UserDto newUser = new UserDto();
            newUser.setEmail(email);
            newUser.setPassword(passwordEncoder.encode(UUID.randomUUID().toString()));
            newUser.setName(name);
            newUser.setNickname(nickname);
            newUser.setPhone(phone);
            userDao.insertUser(newUser);
            // 토큰의 이메일은 소셜 서비스가 인증한 주소이거나 대체 주소다. 인증으로 표시해야 다른 소셜(같은 이메일)로 들어올 때
            // 위의 계정 선점 검사(NAME 있음 + 미인증)에 걸리지 않는다.
            if (!EmailService.isAutoGeneratedEmail(email)) userDao.updateEmailVerified(newUser.getUserId());
            identityService.consumeCertification(impUid, newUser.getUserId(), "SIGNUP");
            insertLink(newUser.getUserId(), provider, providerUserId, email);
            // 역할(ROLE) 기본값은 DB 가 채우므로 다시 읽는다.
            return new HashMap<>(authService.issueTokens(userDao.findByEmail(email)));
        });
    }

    private void insertLink(int userId, String provider, String providerUserId, String email) {
        UserSocialDto dto = new UserSocialDto();
        dto.setUserId(userId);
        dto.setProvider(provider);
        dto.setProviderUserId(providerUserId);
        dto.setProviderEmail(email);
        userSocialDao.insertSocial(dto);
    }

    // 회원이 정한 닉네임이 있으면 그대로 두고, 없을 때만 소셜 서비스의 이름을 보여 준다(바꾼 닉네임이 로그인 때마다 덮였다).
    private static Map<String, Object> withNickname(Map<String, String> tokens, String providerNickname) {
        Map<String, Object> res = new HashMap<>(tokens);
        if (tokens.getOrDefault("nickname", "").isBlank()) res.put("nickname", providerNickname);
        return res;
    }
}
