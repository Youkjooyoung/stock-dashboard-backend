package com.stock.dashboard.service;

import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.stock.dashboard.dao.AdminDao;
import com.stock.dashboard.dao.RefreshTokenDao;
import com.stock.dashboard.dao.UserDao;
import com.stock.dashboard.dto.AdminUserDto;
import com.stock.dashboard.dto.UserDto;
import com.stock.dashboard.exception.BusinessException;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/** 관리자 화면용 조회와 회원 관리(잠금 해제, 권한 변경, 인증 메일 재발송). */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdminService {

    private final AdminDao     adminDao;
    private final EmailService emailService;
    private final UserDao      userDao;
    private final RefreshTokenDao refreshTokenDao;
    private final UserTokenService userTokenService;

    public List<Map<String, Object>> getAllAlerts() {
        return adminDao.selectAllAlerts();
    }

    public List<Map<String, Object>> getAllChats() {
        return adminDao.selectAllChats();
    }

    public List<Map<String, Object>> getAllStocks() {
        return adminDao.selectAllStocks();
    }

    public List<AdminUserDto> getAllUsers() {
        return adminDao.selectAllUsers();
    }

    public Map<String, Object> getStats() {
        return adminDao.selectStats();
    }

    public List<Map<String, Object>> getTopWatchlist() {
        return adminDao.selectTopWatchlist();
    }

    public void resendVerifyEmail(int userId) throws Exception {
        UserDto user = userDao.findById(userId);
        if (user == null) throw new BusinessException("존재하지 않는 회원입니다.");
        if ("Y".equals(user.getEmailVerified())) throw new BusinessException("이미 인증된 회원입니다.");
        // 토큰은 해시로만 저장하므로 예전 링크를 다시 보낼 수 없다. 새 토큰을 만들어 보낸다(예전 링크는 무효).
        String token = userTokenService.issue(user.getUserId(), UserTokenService.EMAIL_VERIFY, UserTokenService.EMAIL_VERIFY_TTL);
        emailService.sendVerificationEmail(user.getEmail(), token);
    }

    public void unlockAccount(int userId) {
        adminDao.unlockAccount(userId);
    }

    /**
     * 회원 권한을 USER ↔ ADMIN 으로 바꾼다. 자기 자신과 마지막 관리자는 바꿀 수 없다(관리자가 한 명도 없게 되는 것을 막는다).
     * 권한이 바뀐 회원의 리프레시 토큰을 지워, 예전 권한이 든 토큰으로 계속 갱신하지 못하게 한다.
     */
    @Transactional
    public void updateUserRole(String actorEmail, int userId) {
        UserDto target = userDao.findById(userId);
        if (target == null) throw new BusinessException("존재하지 않는 회원입니다.");
        if (target.getEmail().equals(actorEmail))
            throw new BusinessException("자기 자신의 권한은 바꿀 수 없습니다.");
        if ("ADMIN".equals(target.getRole()) && adminDao.countActiveAdmins() <= 1)
            throw new BusinessException("마지막 관리자의 권한은 해제할 수 없습니다.");
        adminDao.updateUserRole(userId);
        refreshTokenDao.deleteByUserId(userId);
        log.info("[관리자] 권한 변경: actor={}, targetUserId={}, before={}", actorEmail, userId, target.getRole());
    }
}
