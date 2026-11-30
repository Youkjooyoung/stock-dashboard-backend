package com.stock.dashboard.service;

import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Map;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.stock.dashboard.InputValidator;
import com.stock.dashboard.JwtUtil;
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
    private final BCryptPasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    /** 같은 본인인증 결과(imp_uid)를 두 번 쓰지 못하게 기록한다. */
    public void consumeCertification(String impUid, String email, String purpose) {
        try {
            certificationUseDao.insertUse(impUid, email, purpose);
        } catch (DuplicateKeyException e) {
            throw new BusinessException(HttpStatus.CONFLICT, "이미 사용된 본인인증입니다. 다시 인증해주세요.");
        }
    }

    public Map<String, Object> verifyCertification(String impUid) throws Exception {
        Map<String, String> cert = portoneService.getCertification(impUid);
        Map<String, Object> res = new HashMap<>(cert);

        String name  = cert.get("name");
        String phone = cert.get("phone");
        String phoneNormalized = phone != null ? phone.replaceAll("-", "") : "";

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

    public void changePassword(String email, String verifyToken, String newPassword) {
        if (verifyToken == null || verifyToken.isBlank()) {
            throw new BusinessException("본인인증이 필요합니다.");
        }
        if (!jwtUtil.validateVerifyToken(verifyToken)) {
            throw new BusinessException("본인인증이 만료되었습니다. 다시 인증해주세요.");
        }
        validator.validatePassword(newPassword);
        UserDto user = userService.getUser(email);
        String verifyEmail = jwtUtil.getEmailFromVerifyToken(verifyToken);
        if (!user.getEmail().equals(verifyEmail)) {
            throw new BusinessException("본인인증 정보가 일치하지 않습니다.");
        }
        user.setPassword(passwordEncoder.encode(newPassword));
        userDao.updatePassword(user);
        if ("Y".equals(user.getForcePwChange())) {
            userDao.updateForcePwChange(user.getUserId(), "N");
        }
    }

    @Transactional
    public void deleteAccount(String email, String verifyToken, String deleteReason) {
        if (verifyToken == null || verifyToken.isBlank()) {
            throw new BusinessException("본인인증이 필요합니다.");
        }
        if (!jwtUtil.validateVerifyToken(verifyToken)) {
            throw new BusinessException("본인인증이 만료되었습니다. 다시 인증해주세요.");
        }
        UserDto user = userService.getUser(email);
        String verifyEmail = jwtUtil.getEmailFromVerifyToken(verifyToken);
        if (!user.getEmail().equals(verifyEmail)) {
            throw new BusinessException("본인인증 정보가 일치하지 않습니다.");
        }
        refreshTokenDao.deleteByUserId(user.getUserId());
        userDao.softDeleteUser(user.getUserId(), deleteReason != null ? deleteReason : "");
    }

    @Transactional
    public Map<String, String> verifyIdentityForAction(String email, String impUid) {
        UserDto user = userService.getUser(email);
        if (impUid == null || impUid.isBlank()) throw new BusinessException("본인인증 정보가 없습니다.");

        Map<String, String> certData;
        try {
            certData = portoneService.getCertification(impUid);
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            log.error("[본인인증] PortOne 인증 조회 실패: {}", e.getMessage(), e);
            throw new BusinessException("본인인증 정보 확인에 실패했습니다.");
        }

        // PortoneService 가 "완료된 인증 + 이름·전화번호 있음"을 보장한다.
        String certName  = certData.get("name");
        String certPhone = normalizePhone(certData.get("phone"));

        // 이름·전화번호를 등록한 회원은 인증 결과와 반드시 같아야 한다.
        boolean hasIdentity = user.getName() != null && !user.getName().isBlank()
                && user.getPhone() != null && !user.getPhone().isBlank();
        if (hasIdentity && (!user.getName().equals(certName) || !normalizePhone(user.getPhone()).equals(certPhone))) {
            throw new BusinessException("본인인증 정보가 회원 정보와 일치하지 않습니다.");
        }
        // 소셜 가입자처럼 등록 정보가 없으면 첫 본인인증 결과를 등록한다. 다음부터는 이 정보와 대조한다.
        if (!hasIdentity) {
            UserIdentityResultDto owner = userDao.findActiveMemberByIdentity(certName, certPhone);
            if (owner != null && owner.getUserId() != user.getUserId())
                throw new BusinessException(HttpStatus.CONFLICT, "이미 다른 계정에 등록된 본인인증 정보입니다.");
            userDao.updateIdentity(user.getUserId(), certName, certPhone);
        }
        consumeCertification(impUid, user.getEmail(), "VERIFY");

        String verifyToken = jwtUtil.generateVerifyToken(user.getEmail());
        return Map.of("verifyToken", verifyToken);
    }

    @Transactional
    public Map<String, String> recoverAccount(String email, String name, String phone) {
        UserDto deletedUser = userDao.findByEmailIncludeDeleted(email);
        if (deletedUser == null || deletedUser.getDeletedAt() == null) {
            throw new BusinessException("복구 가능한 계정이 없습니다.");
        }
        long diffMs = System.currentTimeMillis() - deletedUser.getDeletedAt().getTime();
        long twoWeeksMs = 14L * 24 * 60 * 60 * 1000;
        if (diffMs > twoWeeksMs) {
            throw new BusinessException("복구 기간(2주)이 만료된 계정입니다.");
        }
        if (name == null || phone == null
                || !name.equals(deletedUser.getName())
                || !normalizePhone(phone).equals(normalizePhone(deletedUser.getPhone()))) {
            throw new BusinessException("본인인증 정보가 탈퇴 계정 정보와 일치하지 않습니다.");
        }
        String tempPassword = generateTempPassword();
        deletedUser.setPassword(passwordEncoder.encode(tempPassword));
        userDao.updatePassword(deletedUser);
        userDao.restoreUser(deletedUser.getUserId());
        userDao.updateForcePwChange(deletedUser.getUserId(), "Y");
        try {
            emailService.sendTempPasswordEmail(email, tempPassword);
        } catch (Exception e) {
            log.error("[복구] 임시 비밀번호 이메일 발송 실패: {}", e.getMessage(), e);
            throw new BusinessException("임시 비밀번호 이메일 발송에 실패했습니다.");
        }
        return Map.of("message", "계정이 복구되었습니다. 이메일로 발송된 임시 비밀번호로 로그인해주세요.");
    }

    public Map<String, Object> checkDeletedAccount(String email) {
        UserDto user = userDao.findByEmailIncludeDeleted(email);
        Map<String, Object> result = new HashMap<>();
        if (user != null && user.getDeletedAt() != null) {
            long diffMs = System.currentTimeMillis() - user.getDeletedAt().getTime();
            long twoWeeksMs = 14L * 24 * 60 * 60 * 1000;
            if (diffMs <= twoWeeksMs) {
                result.put("deleted", true);
                result.put("recoverable", true);
                return result;
            }
        }
        result.put("deleted", false);
        result.put("recoverable", false);
        return result;
    }

    static String normalizePhone(String phone) {
        return phone != null ? phone.replace("-", "") : "";
    }

    private String generateTempPassword() {
        String chars = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghjkmnpqrstuvwxyz23456789!@#$";
        SecureRandom random = new SecureRandom();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 10; i++) {
            sb.append(chars.charAt(random.nextInt(chars.length())));
        }
        return sb.toString();
    }

    private String maskEmail(String email) {
        if (email == null || email.isBlank()) return null;
        if (isAutoGeneratedEmail(email)) return null;
        int at = email.indexOf('@');
        if (at < 1) return null;
        String local  = email.substring(0, at);
        String domain = email.substring(at);
        return (local.length() == 1 ? local : local.substring(0, 2)) + "***" + domain;
    }

    private boolean isAutoGeneratedEmail(String email) {
        return email != null && (email.startsWith("kakao_") || email.startsWith("google_"));
    }
}
