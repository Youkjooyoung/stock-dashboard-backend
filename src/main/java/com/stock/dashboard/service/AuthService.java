package com.stock.dashboard.service;

import java.time.Clock;
import java.time.Duration;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.stock.dashboard.validation.InputValidator;
import com.stock.dashboard.security.JwtUtil;
import com.stock.dashboard.dao.RefreshTokenDao;
import com.stock.dashboard.dao.UserDao;
import com.stock.dashboard.dto.RefreshTokenDto;
import com.stock.dashboard.dto.UserDto;
import com.stock.dashboard.dto.UserLoginRequest;
import com.stock.dashboard.dto.UserSignupRequest;
import com.stock.dashboard.dto.UserTokenDto;
import com.stock.dashboard.exception.BusinessException;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/** 이메일 가입·로그인·토큰·이메일 인증·비밀번호 찾기. */
@Slf4j
@Service
@RequiredArgsConstructor
public class AuthService {

    private final EmailService          emailService;
    private final IdentityService       identityService;
    private final InputValidator        validator;
    private final JwtUtil               jwtUtil;
    private final PortoneService        portoneService;
    private final RefreshTokenDao       refreshTokenDao;
    private final UserDao               userDao;
    private final UserTokenService      userTokenService;
    private final PlatformTransactionManager txManager;
    private final BCryptPasswordEncoder passwordEncoder = new BCryptPasswordEncoder();
    // 비밀번호 재설정·인증 메일은 회원마다 1시간에 3통까지(합쳐서) 보낸다.
    private final RequestLimiter        mailLimiter = new RequestLimiter(3, Duration.ofHours(1), Clock.systemUTC());

    private static final int    MAX_LOGIN_FAILURES = 5;    // 같은 IP·같은 계정 15분 기준
    private final RequestLimiter        loginFailLimiter = new RequestLimiter(MAX_LOGIN_FAILURES, Duration.ofMinutes(15), Clock.systemUTC());
    // 리프레시 토큰을 바꾼 뒤 예전 토큰을 받아 주는 시간(여러 탭 동시 갱신용).
    private static final int    ROTATION_GRACE_SECONDS = 30;
    // 계정 누적 실패 잠금 기준은 UserMapper.updateLoginFail 의 20 이다(여러 IP 로 나눈 대입 공격 대비).

    /**
     * 이메일 회원가입. 본인인증(PortOne) 결과와 입력한 이름·전화번호가 같아야 가입되고, 인증 메일을 보낸다.
     * PortOne 조회는 트랜잭션 밖에서 한다(외부 응답을 기다리는 동안 DB 연결을 잡지 않게).
     * 저장과 인증 메일은 한 트랜잭션이라, 메일 발송이 실패하면 가입도 되돌린다.
     */
    public void signup(UserSignupRequest req) throws Exception {
        validator.validateEmail(req.getEmail());
        validator.validatePassword(req.getPassword());
        validator.validateNickname(req.getNickname());
        validator.validatePhone(req.getPhone());

        // 탈퇴한 회원의 이메일도 파기(14일 뒤) 전까지 USERS 에 남아 있다. 저장 단계 키 중복으로 실패하면 쓴 본인인증만 날아갔다.
        UserDto existing = userDao.findByEmailIncludeDeleted(req.getEmail());
        if (existing != null && existing.getDeletedAt() != null)
            throw new BusinessException("탈퇴 처리 중인 이메일입니다. 탈퇴 14일 안이면 계정 복구를 이용해 주십시오.");
        if (existing != null)
            throw new BusinessException("이미 사용 중인 이메일입니다.");

        Map<String, String> certData = portoneService.getCertification(req.getImpUid());
        IdentityService.requireSignupAge(certData.get("birth"));
        // 이름·전화번호는 사용자가 보낸 값이 아니라 본인인증 결과와 같아야 한다.
        if (!certData.get("name").equals(req.getName())
                || !IdentityService.normalizePhone(certData.get("phone")).equals(IdentityService.normalizePhone(req.getPhone())))
            throw new BusinessException("본인인증 정보와 입력한 이름 또는 휴대폰 번호가 다릅니다.");

        UserDto dto = new UserDto();
        dto.setEmail(req.getEmail());
        dto.setPassword(passwordEncoder.encode(req.getPassword()));
        dto.setName(certData.get("name"));
        dto.setNickname(req.getNickname());
        dto.setPhone(IdentityService.normalizePhone(certData.get("phone")));

        new TransactionTemplate(txManager).executeWithoutResult(status -> {
            userDao.insertUser(dto);
            // 본인인증 1회 사용 기록에 새 USER_ID 를 남긴다. 이미 쓴 인증이면 409 로 가입 전체가 롤백된다.
            identityService.consumeCertification(req.getImpUid(), dto.getUserId(), "SIGNUP");
            String token = userTokenService.issue(dto.getUserId(), UserTokenService.EMAIL_VERIFY, UserTokenService.EMAIL_VERIFY_TTL);
            try {
                emailService.sendVerificationEmail(dto.getEmail(), token);
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new BusinessException(HttpStatus.BAD_GATEWAY, EmailService.SEND_FAILED);
            }
        });
    }

    /**
     * 이메일 로그인. 같은 IP 에서 5번 틀리면 그 IP 를 15분 막고, 계정은 누적 20번 실패하면 15분 잠긴다(UserMapper.updateLoginFail).
     * 성공하면 액세스·리프레시 토큰과 사용자 정보를 돌려준다.
     */
    public Map<String, String> login(UserLoginRequest req, String clientIp) {
        // 관리자 계정 아이디는 이메일 형식이 아닌 "admin" 이라 형식 검사에서 뺀다.
        if (!"admin".equals(req.getEmail())) {
            validator.validateEmail(req.getEmail());
        }

        // 같은 IP 에서 같은 계정으로 5번 틀리면 그 IP 만 15분 막는다.
        // 계정 자체를 5번에 잠그면 남이 내 이메일로 일부러 틀려 내 계정을 계속 잠글 수 있었다.
        // 여러 IP 로 나눈 대입 공격은 계정 누적 실패(20번, UserMapper.updateLoginFail)로 막는다.
        String throttleKey = String.valueOf(req.getEmail()).toLowerCase() + "|" + clientIp;

        // 없는 이메일은 제한기 키를 만들지 않는다(아무 문자열로 메모리가 늘지 않게).
        UserDto user = userDao.findByEmail(req.getEmail());
        // 가입 여부는 check-email 과 "비밀번호가 틀렸습니다"로 이미 알 수 있어, 없는 회원은 그대로 알린다.
        if (user == null)
            throw new BusinessException("존재하지 않는 회원입니다.");
        ensureNotLocked(user);

        // 비밀번호 비교 전에 시도를 먼저 기록한다. 확인과 기록 사이가 벌어지면 동시 요청이 모두 한도 검사를 통과했다.
        if (!loginFailLimiter.tryAcquire(throttleKey))
            throw ipThrottled(throttleKey);

        if (!passwordEncoder.matches(req.getPassword(), user.getPassword())) {
            userDao.updateLoginFail(req.getEmail());
            int remaining = MAX_LOGIN_FAILURES - loginFailLimiter.count(throttleKey);
            if (remaining <= 0) throw ipThrottled(throttleKey);
            throw new BusinessException("비밀번호가 틀렸습니다. 남은 시도: " + remaining + "회");
        }
        loginFailLimiter.release(throttleKey);
        // 비밀번호가 맞은 뒤에만 알려 준다(비밀번호를 몰라도 가입 여부를 알 수 있던 문제).
        if (!"Y".equals(user.getEmailVerified()))
            throw new BusinessException("이메일 인증이 필요합니다.");

        userDao.resetLoginFail(req.getEmail());
        Map<String, String> tokens = issueTokens(user);
        if ("Y".equals(user.getForcePwChange())) {
            tokens.put("forcePwChange", "Y");
        }
        return tokens;
    }

    /**
     * 잠긴 계정은 LOCKED_UNTIL(마지막 실패 후 15분)이 지나면 자동으로 풀린다.
     * 예전에는 관리자만 풀 수 있어서, 남의 이메일로 5번 틀리면 그 계정을 영구히 막을 수 있었다.
     * LOCKED_UNTIL 이 없는 잠금(관리자 처리 대상)은 그대로 막는다.
     */
    // 같은 IP·같은 계정의 비밀번호 로그인만 막힌다. 소셜 로그인은 비밀번호 추측이 아니라 막지 않는다(막으면 남이 일부러 틀려 내 로그인을 모두 막을 수 있다).
    private BusinessException ipThrottled(String throttleKey) {
        return new BusinessException(HttpStatus.TOO_MANY_REQUESTS, "이 기기에서 비밀번호를 여러 번 틀려 비밀번호 로그인이 제한되었습니다. "
                + minutesLeft(loginFailLimiter.retryAfter(throttleKey)) + "분 뒤 다시 시도하거나, 소셜 로그인 또는 비밀번호 찾기를 이용해 주십시오.");
    }

    private static long minutesLeft(Duration d) {
        return Math.max(1, (d.getSeconds() + 59) / 60);
    }

    public void ensureNotLocked(UserDto user) {
        if (!"Y".equals(user.getAccountLocked())) return;
        Date until = user.getLockedUntil();
        if (until == null)
            throw new BusinessException(HttpStatus.FORBIDDEN, "계정이 잠겼습니다. 관리자에게 문의해 주십시오.");
        if (new Date().before(until))
            throw new BusinessException(HttpStatus.FORBIDDEN,
                    "로그인 실패가 많아 계정이 잠겼습니다. " + minutesLeft(Duration.ofMillis(until.getTime() - System.currentTimeMillis())) + "분 뒤 다시 시도해 주십시오.");
        userDao.resetLoginFail(user.getEmail());
        user.setAccountLocked("N");
        user.setLockedUntil(null);
    }

    /**
     * 리프레시 토큰으로 새 액세스 토큰과 새 리프레시 토큰을 발급한다(rotation).
     * 서명이 맞아도 DB 에 저장된 토큰이어야 하고, 쓴 토큰은 바로 무효가 된다.
     * 그래서 훔친 리프레시 토큰은 주인이 한 번 갱신하면 더는 쓸 수 없다.
     * 도난 의심 분기는 로그인을 모두 지운 뒤 예외를 던지므로, 그 삭제가 롤백되지 않게 BusinessException 은 커밋한다.
     */
    @Transactional(noRollbackFor = BusinessException.class)
    public Map<String, String> refresh(String refreshToken) {
        String email = jwtUtil.getEmailFromRefresh(refreshToken);
        if (email == null)
            throw new BusinessException(HttpStatus.UNAUTHORIZED, "로그인 정보가 올바르지 않습니다. 다시 로그인해 주십시오.");
        UserDto user = userDao.findByEmail(email);
        if (user == null)
            throw new BusinessException(HttpStatus.UNAUTHORIZED, "로그인 정보가 만료되었습니다. 다시 로그인해 주십시오.");
        String accessToken = jwtUtil.generateAccessToken(user.getEmail(), user.getRole());

        RefreshTokenDto current = refreshTokenDao.findByToken(refreshToken);
        if (current != null && current.getUserId() == user.getUserId()) {
            String next = jwtUtil.generateRefreshToken(user.getEmail());
            refreshTokenDao.rotate(current.getTokenId(), next, jwtUtil.getRefreshExpiredAt(), ROTATION_GRACE_SECONDS);
            return Map.of("accessToken", accessToken, "refreshToken", next);
        }

        // 방금 교체된 예전 토큰: 다른 탭이 거의 동시에 갱신한 경우라 지금 토큰을 다시 준다.
        RefreshTokenDto rotated = refreshTokenDao.findByPrevToken(refreshToken);
        if (rotated != null && rotated.getUserId() == user.getUserId()) {
            if (rotated.getPrevValidUntil() != null && rotated.getPrevValidUntil().after(new Date())) {
                return Map.of("accessToken", accessToken, "refreshToken", rotated.getToken());
            }
            // 한참 지난 예전 토큰을 누가 다시 썼다 = 도난 의심. 이 사용자의 로그인을 모두 끊는다.
            refreshTokenDao.deleteByUserId(user.getUserId());
            log.warn("[토큰] 교체된 리프레시 토큰 재사용 감지, 로그인 모두 해제: userId={}", user.getUserId());
        }
        throw new BusinessException(HttpStatus.UNAUTHORIZED, "로그인 정보가 만료되었습니다. 다시 로그인해 주십시오.");
    }

    public void logout(String refreshToken) {
        String email = jwtUtil.getEmailFromRefresh(refreshToken);
        if (email == null) return;
        UserDto user = userDao.findByEmail(email);
        if (user != null) refreshTokenDao.deleteByUserId(user.getUserId());
    }

    /**
     * 비밀번호 재설정 메일을 보낸다. 링크의 토큰은 1시간 동안 유효하다.
     * 가입 여부를 알려주지 않도록 없는 이메일이거나 발송 한도를 넘어도 조용히 끝낸다(응답은 항상 같다).
     */
    public void forgotPassword(String email) throws Exception {
        UserDto user = userDao.findByEmail(email);
        // 소셜 대체 주소(kakao_123@kakao.com)는 회원의 메일함이 아니다. 그 이름의 메일 계정을 만든 사람이 재설정 링크를 받을 수 있었다.
        if (user == null || EmailService.isAutoGeneratedEmail(user.getEmail()) || !acquireMailQuota(user)) return;

        String token = userTokenService.issue(user.getUserId(), UserTokenService.PASSWORD_RESET, UserTokenService.PASSWORD_RESET_TTL);
        try {
            emailService.sendPasswordResetEmail(email, token);
        } catch (Exception e) {
            releaseMailQuota(user);
            throw e;
        }
    }

    @Transactional
    public void resetPassword(String token, String newPassword) {
        validator.validatePassword(newPassword);

        UserTokenDto found = userTokenService.find(UserTokenService.PASSWORD_RESET, token);
        if (found == null) throw new BusinessException("올바르지 않은 링크입니다.");
        if (new Date().after(found.getExpiresAt()))
            throw new BusinessException("만료된 링크입니다. 다시 요청해 주십시오.");

        UserDto user = new UserDto();
        user.setUserId(found.getUserId());
        user.setPassword(passwordEncoder.encode(newPassword));
        userDao.updatePassword(user);
        // 복구 뒤 "비밀번호 변경 필요" 표시가 남으면, 방금 정한 비밀번호를 유료 본인인증으로 또 바꿔야 했다.
        userDao.updateForcePwChange(found.getUserId(), "N");
        userTokenService.delete(found.getUserId(), UserTokenService.PASSWORD_RESET);
        // 비밀번호를 재설정하면 기존 로그인(리프레시 토큰)을 모두 끊는다.
        refreshTokenDao.deleteByUserId(found.getUserId());
    }

    /** 인증 메일 링크 확인. 없는 토큰이거나 24시간이 지났으면 false(인증 메일을 다시 받아야 한다). */
    @Transactional
    public boolean verifyEmail(String token) {
        UserTokenDto found = userTokenService.find(UserTokenService.EMAIL_VERIFY, token);
        if (found == null || new Date().after(found.getExpiresAt())) return false;
        userDao.updateEmailVerified(found.getUserId());
        userTokenService.delete(found.getUserId(), UserTokenService.EMAIL_VERIFY);
        return true;
    }

    /** 인증 메일을 다시 보낸다. forgotPassword 와 같은 이유로 보낼 수 없는 경우에도 조용히 끝낸다. */
    public void resendVerifyEmail(String email) throws Exception {
        UserDto user = userDao.findByEmail(email);
        if (user == null || "Y".equals(user.getEmailVerified()) || EmailService.isAutoGeneratedEmail(user.getEmail())
                || !acquireMailQuota(user)) return;
        String token = userTokenService.issue(user.getUserId(), UserTokenService.EMAIL_VERIFY, UserTokenService.EMAIL_VERIFY_TTL);
        try {
            emailService.sendVerificationEmail(email, token);
        } catch (Exception e) {
            releaseMailQuota(user);
            throw e;
        }
    }

    public boolean checkEmailExists(String email) {
        return userDao.checkEmailExists(email) > 0;
    }

    // 메일 폭탄·발송 비용을 막는 회원별 한도. 키는 회원 ID 라 개수가 회원 수로 정해진다.
    private boolean acquireMailQuota(UserDto user) {
        if (mailLimiter.tryAcquire(String.valueOf(user.getUserId()))) return true;
        log.warn("[메일] 회원별 발송 한도 초과: userId={}", user.getUserId());
        return false;
    }

    // 보내지 못한 메일은 한도에 넣지 않는다(발송 서비스 장애 때 회원이 1시간 동안 메일을 못 받게 되지 않게).
    private void releaseMailQuota(UserDto user) {
        mailLimiter.release(String.valueOf(user.getUserId()));
    }

    // 로그인 성공 시 토큰 발급. 리프레시 토큰은 사용자당 하나만 DB 에 두어, 새로 로그인하면 예전 기기의 토큰은 무효가 된다.
    public Map<String, String> issueTokens(UserDto user) {
        String accessToken  = jwtUtil.generateAccessToken(user.getEmail(), user.getRole());
        String refreshToken = replaceRefreshToken(user);

        Map<String, String> tokens = new HashMap<>();
        tokens.put("accessToken",  accessToken);
        tokens.put("refreshToken", refreshToken);
        tokens.put("email",        user.getEmail());
        tokens.put("userId",       String.valueOf(user.getUserId()));
        tokens.put("role",         user.getRole() != null ? user.getRole() : "USER");
        tokens.put("nickname",     user.getNickname() != null ? user.getNickname() : "");
        return tokens;
    }

    // 사용자의 리프레시 토큰을 새로 만들어 DB 의 것을 바꾼다. 사용자당 하나만 두므로 예전 토큰은 무효가 된다.
    private String replaceRefreshToken(UserDto user) {
        String refreshToken = jwtUtil.generateRefreshToken(user.getEmail());
        refreshTokenDao.deleteByUserId(user.getUserId());

        RefreshTokenDto rtDto = new RefreshTokenDto();
        rtDto.setUserId(user.getUserId());
        rtDto.setToken(refreshToken);
        rtDto.setExpiredAt(jwtUtil.getRefreshExpiredAt());
        refreshTokenDao.insertRefreshToken(rtDto);
        return refreshToken;
    }
}
