package com.stock.dashboard.service;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.Period;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.Map;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.stock.dashboard.validation.InputValidator;
import com.stock.dashboard.security.JwtUtil;
import com.stock.dashboard.dao.CertificationUseDao;
import com.stock.dashboard.dao.RefreshTokenDao;
import com.stock.dashboard.dao.UserDao;
import com.stock.dashboard.dto.UserDto;
import com.stock.dashboard.dto.UserIdentityResultDto;
import com.stock.dashboard.exception.BusinessException;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/** 본인인증(PortOne)과 본인인증이 필요한 작업: 비밀번호 변경·탈퇴·탈퇴 계정 복구. */
@Slf4j
@Service
@RequiredArgsConstructor
public class IdentityService {

    private final CertificationUseDao   certificationUseDao;
    private final EmailService          emailService;
    private final InputValidator        validator;
    private final JwtUtil               jwtUtil;
    private final PortoneService        portoneService;
    private final RefreshTokenDao       refreshTokenDao;
    private final UserDao               userDao;
    private final UserService           userService;
    private final PlatformTransactionManager txManager;
    private final BCryptPasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    // 탈퇴 후 이 기간 안에는 계정을 복구할 수 있다. 지나면 AccountPurgeService 가 같은 값으로 파기한다.
    static final int            RECOVERY_DAYS = 14;
    private static final int    DELETE_REASON_MAX = 500;   // USERS.DELETE_REASON VARCHAR(500)
    // 가입 가능한 만 나이. 나이는 한국 날짜로 센다(서버 시간대와 무관).
    static final int            MIN_SIGNUP_AGE = 14;
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final int    TEMP_PASSWORD_LENGTH = 10;
    // 헷갈리기 쉬운 글자(I, l, O, 0, 1)를 뺀 임시 비밀번호용 문자
    private static final String TEMP_PASSWORD_CHARS =
            "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghjkmnpqrstuvwxyz23456789!@#$";
    private static final SecureRandom RANDOM = new SecureRandom();
    // 키는 PortOne 이 완료로 확인한 impUid 뿐이라 개수가 정해져 있다.
    // shortcut: 서버 메모리라 재시작하면 잊는다(가입·복구에 쓴 impUid 는 CERTIFICATION_USE 로 계속 막힘). 서버를 늘리면 공용 저장소로 옮긴다.
    private final RequestLimiter certifyOnce = new RequestLimiter(1, Duration.ofHours(1), Clock.systemUTC());

    /** 같은 본인인증 결과(imp_uid)를 두 번 쓰지 못하게 기록한다. 회원이 파기돼도 기록은 남고 USER_ID 만 비워진다. */
    public void consumeCertification(String impUid, int userId, String purpose) {
        try {
            certificationUseDao.insertUse(impUid, userId, purpose);
        } catch (DuplicateKeyException e) {
            throw new BusinessException(HttpStatus.CONFLICT, "이미 사용한 본인인증입니다. 다시 인증해 주십시오.");
        }
    }

    /**
     * 가입 화면의 본인인증 확인. 인증 결과(이름·전화번호)를 돌려주고,
     * 같은 사람이 이미 가입했으면 기존 계정 정보(가입 방식, 가린 이메일)도 함께 알려준다.
     */
    public Map<String, Object> verifyCertification(String impUid) throws Exception {
        Map<String, String> cert = portoneService.getCertification(impUid);
        requireSignupAge(cert.get("birth"));
        // 로그인 없이 부르는 API 라, impUid 만 알면 남의 실명·전화번호를 몇 번이든 볼 수 있었다. 한 번만 보여 준다.
        if (certificationUseDao.countByImpUid(impUid) > 0 || !certifyOnce.tryAcquire(impUid))
            throw new BusinessException(HttpStatus.CONFLICT, "이미 확인한 본인인증입니다. 다시 인증해 주십시오.");
        String name  = cert.get("name");
        String phoneNormalized = normalizePhone(cert.get("phone"));

        // 가입 화면에 필요한 이름·전화번호만 돌려준다(생년월일 등은 보내지 않는다).
        Map<String, Object> res = new HashMap<>();
        res.put("name", name);
        res.put("phone", cert.get("phone"));

        UserIdentityResultDto found =
            (name != null && !name.isBlank() && !phoneNormalized.isBlank())
                ? userDao.findActiveMemberByIdentity(name, phoneNormalized)
                : null;

        if (found != null) {
            res.put("existingMember", true);
            res.put("existingProvider", found.getProvider() != null ? found.getProvider() : "EMAIL");
            res.put("existingMaskedEmail", maskEmail(found.getEmail()));
        } else {
            res.put("existingMember", false);
            res.put("existingProvider", null);
            res.put("existingMaskedEmail", null);
        }
        return res;
    }

    /** 로그인한 사용자의 비밀번호 변경. 5분 안에 받은 본인인증 토큰(verifyToken)이 있어야 한다. */
    @Transactional
    public void changePassword(String email, String verifyToken, String newPassword) {
        String tokenEmail = requireVerifyToken(verifyToken);
        validator.validatePassword(newPassword);
        UserDto user = getVerifiedUser(email, tokenEmail);
        user.setPassword(passwordEncoder.encode(newPassword));
        userDao.updatePassword(user);
        // 비밀번호를 바꾸면 다른 기기의 로그인(리프레시 토큰)을 끊는다. 이 기기는 다시 로그인한다.
        refreshTokenDao.deleteByUserId(user.getUserId());
        if ("Y".equals(user.getForcePwChange())) {
            userDao.updateForcePwChange(user.getUserId(), "N");
        }
    }

    /**
     * 회원 탈퇴. 바로 지우지 않고 DELETED_AT 만 기록한다(소프트 삭제).
     * 14일 안에는 recoverAccount 로 되살릴 수 있다.
     */
    @Transactional
    public void deleteAccount(String email, String verifyToken, String deleteReason) {
        String tokenEmail = requireVerifyToken(verifyToken);
        if (deleteReason != null && deleteReason.length() > DELETE_REASON_MAX)
            throw new BusinessException("탈퇴 사유는 " + DELETE_REASON_MAX + "자까지 입력할 수 있습니다.");
        UserDto user = getVerifiedUser(email, tokenEmail);
        if ("ADMIN".equals(user.getRole()))
            throw new BusinessException(HttpStatus.FORBIDDEN, "관리자 계정은 탈퇴할 수 없습니다.");
        refreshTokenDao.deleteByUserId(user.getUserId());
        userDao.softDeleteUser(user.getUserId(), deleteReason != null ? deleteReason : "");
    }

    /**
     * 비밀번호 변경·탈퇴 전에 휴대폰 본인인증을 확인하고, 5분짜리 본인인증 토큰(verifyToken)을 발급한다.
     * PortOne 조회는 트랜잭션 밖에서 하고, 저장(본인정보 등록·인증 사용 기록)만 트랜잭션으로 묶는다.
     */
    public Map<String, String> verifyIdentityForAction(String email, String impUid) {
        UserDto user = userService.getUser(email);
        Map<String, String> certData = fetchCertification(impUid);
        return new TransactionTemplate(txManager).execute(status -> issueVerifyToken(user, impUid, certData));
    }

    private Map<String, String> issueVerifyToken(UserDto user, String impUid, Map<String, String> certData) {

        // PortoneService 가 "완료된 인증 + 이름·전화번호 있음"을 보장한다.
        String certName  = certData.get("name");
        String certPhone = normalizePhone(certData.get("phone"));

        // 이름·전화번호를 등록한 회원은 인증 결과와 반드시 같아야 한다.
        boolean hasIdentity = user.getName() != null && !user.getName().isBlank()
                && user.getPhone() != null && !user.getPhone().isBlank();
        if (hasIdentity && (!user.getName().equals(certName) || !normalizePhone(user.getPhone()).equals(certPhone))) {
            throw new BusinessException("본인인증 정보가 회원 정보와 다릅니다.");
        }
        // 소셜 가입자처럼 등록 정보가 없으면 첫 본인인증 결과를 등록한다. 다음부터는 이 정보와 대조한다.
        if (!hasIdentity) {
            UserIdentityResultDto owner = userDao.findActiveMemberByIdentity(certName, certPhone);
            if (owner != null && owner.getUserId() != user.getUserId())
                throw new BusinessException(HttpStatus.CONFLICT, "이미 다른 계정에 등록된 본인인증 정보입니다.");
            userDao.updateIdentity(user.getUserId(), certName, certPhone);
        }
        consumeCertification(impUid, user.getUserId(), "VERIFY");

        String verifyToken = jwtUtil.generateVerifyToken(user.getEmail());
        return Map.of("verifyToken", verifyToken);
    }

    /**
     * 탈퇴 14일 이내 계정 복구. 휴대폰 본인인증(PortOne) 결과가 탈퇴 계정의 이름·전화번호와 같으면 계정을 되살리고
     * 임시 비밀번호를 메일로 보낸 뒤, 다음 로그인 때 비밀번호를 바꾸도록 표시한다.
     * 요청에 담긴 이름·전화번호는 믿지 않는다(남의 정보를 알면 그 사람 계정을 되살릴 수 있었다).
     * PortOne 조회는 트랜잭션 밖에서 하고, 복구와 임시 비밀번호 메일은 한 트랜잭션이다(메일이 실패하면 복구도 되돌린다).
     */
    public Map<String, String> recoverAccount(String email, String impUid) {
        UserDto deletedUser = userDao.findByEmailIncludeDeleted(email);
        if (deletedUser == null || deletedUser.getDeletedAt() == null) {
            throw new BusinessException("복구할 수 있는 계정이 없습니다.");
        }
        if (!isWithinRecoveryPeriod(deletedUser)) {
            throw new BusinessException("복구 기간(2주)이 지난 계정입니다.");
        }
        Map<String, String> cert = fetchCertification(impUid);
        if (!cert.get("name").equals(deletedUser.getName())
                || !normalizePhone(cert.get("phone")).equals(normalizePhone(deletedUser.getPhone()))) {
            throw new BusinessException("본인인증 정보가 탈퇴 계정 정보와 다릅니다.");
        }
        return new TransactionTemplate(txManager).execute(status -> restore(email, impUid, deletedUser));
    }

    private Map<String, String> restore(String email, String impUid, UserDto deletedUser) {
        consumeCertification(impUid, deletedUser.getUserId(), "RECOVER");
        // 소셜 대체 이메일(kakao_…@kakao.com)은 메일을 받을 수 없다. 비밀번호 없이 되살리고 소셜 로그인으로 들어오게 한다.
        if (EmailService.isAutoGeneratedEmail(email)) {
            userDao.restoreUser(deletedUser.getUserId());
            return Map.of("message", "계정을 복구했습니다. 가입하신 카카오·구글 로그인으로 이용해 주십시오.");
        }
        String tempPassword = generateTempPassword();
        deletedUser.setPassword(passwordEncoder.encode(tempPassword));
        userDao.updatePassword(deletedUser);
        userDao.restoreUser(deletedUser.getUserId());
        userDao.updateForcePwChange(deletedUser.getUserId(), "Y");
        try {
            emailService.sendTempPasswordEmail(email, tempPassword);
        } catch (BusinessException e) {
            throw e; // 메일 서버 장애 안내(502)를 그대로 보낸다
        } catch (Exception e) {
            log.error("[복구] 임시 비밀번호 이메일 발송 실패: {}", e.getMessage(), e);
            throw new BusinessException("임시 비밀번호 메일을 보내지 못했습니다. 잠시 후 다시 시도해 주십시오.");
        }
        return Map.of("message", "계정을 복구했습니다. 메일로 보낸 임시 비밀번호로 로그인해 주십시오.");
    }

    /** 가입 화면에서 쓰는 확인: 이 이메일이 복구 가능한(탈퇴 14일 이내) 계정인지 알려준다. */
    public Map<String, Object> checkDeletedAccount(String email) {
        UserDto user = userDao.findByEmailIncludeDeleted(email);
        boolean recoverable = user != null && user.getDeletedAt() != null && isWithinRecoveryPeriod(user);
        return Map.of("deleted", recoverable, "recoverable", recoverable);
    }

    // PortOne 인증 결과 조회. 완료된 인증이고 이름·전화번호가 있음을 PortoneService 가 보장한다.
    private Map<String, String> fetchCertification(String impUid) {
        try {
            return portoneService.getCertification(impUid);
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            log.error("[본인인증] PortOne 인증 조회 실패: {}", e.getMessage(), e);
            throw new BusinessException("본인인증 정보를 확인하지 못했습니다. 다시 인증해 주십시오.");
        }
    }

    /** 만 나이. 생일이 지나야 한 살 더한다(2월 29일생은 평년에는 3월 1일에). */
    static int age(LocalDate birth, LocalDate today) {
        return Period.between(birth, today).getYears();
    }

    /**
     * 만 14세 미만은 법정대리인 동의 절차가 없어 가입을 막는다(개인정보 보호법 제22조의2).
     * birthday 는 PortOne 본인인증 결과(YYYY-MM-DD)다. 없거나 형식이 틀리면 나이를 알 수 없으므로 막는다.
     */
    static void requireSignupAge(String birthday, LocalDate today) {
        LocalDate birth;
        try {
            birth = LocalDate.parse(birthday == null ? "" : birthday);
        } catch (DateTimeParseException e) {
            // 생년월일 값은 개인정보라 남기지 않는다.
            log.warn("[본인인증] 생년월일 없음 또는 형식 오류: length={}", birthday == null ? -1 : birthday.length());
            throw new BusinessException("본인인증 결과에서 생년월일을 확인할 수 없습니다. 다시 인증해 주십시오.");
        }
        if (age(birth, today) < MIN_SIGNUP_AGE)
            throw new BusinessException(HttpStatus.FORBIDDEN, "만 14세 미만은 가입할 수 없습니다.");
    }

    static void requireSignupAge(String birthday) {
        requireSignupAge(birthday, LocalDate.now(SEOUL));
    }

    static boolean isWithinRecoveryPeriod(UserDto deletedUser) {
        long elapsedMs = System.currentTimeMillis() - deletedUser.getDeletedAt().getTime();
        return elapsedMs <= Duration.ofDays(RECOVERY_DAYS).toMillis();
    }

    /** 본인인증 토큰을 검사하고 그 토큰의 이메일을 돌려준다. */
    private String requireVerifyToken(String verifyToken) {
        if (verifyToken == null || verifyToken.isBlank()) {
            throw new BusinessException("본인인증이 필요합니다.");
        }
        String tokenEmail = jwtUtil.getEmailFromVerifyToken(verifyToken);
        if (tokenEmail == null) {
            throw new BusinessException("본인인증이 만료되었습니다. 다시 인증해 주십시오.");
        }
        return tokenEmail;
    }

    // 본인인증 토큰은 로그인한 본인의 것이어야 한다(남이 받은 토큰으로 내 계정을 바꾸지 못하게).
    private UserDto getVerifiedUser(String email, String tokenEmail) {
        UserDto user = userService.getUser(email);
        if (!user.getEmail().equals(tokenEmail)) {
            throw new BusinessException("본인인증 정보가 다릅니다.");
        }
        return user;
    }

    static String normalizePhone(String phone) {
        return phone != null ? phone.replace("-", "") : "";
    }

    private static String generateTempPassword() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < TEMP_PASSWORD_LENGTH; i++) {
            sb.append(TEMP_PASSWORD_CHARS.charAt(RANDOM.nextInt(TEMP_PASSWORD_CHARS.length())));
        }
        return sb.toString();
    }

    // 기존 계정 안내용으로 이메일 앞 두 글자만 보여준다. 예) hong@test.com → ho***@test.com. 소셜 대체 주소는 보여 주지 않는다.
    static String maskEmail(String email) {
        if (email == null || EmailService.isAutoGeneratedEmail(email) || email.indexOf('@') < 1) return null;
        return EmailService.maskEmail(email);
    }
}
