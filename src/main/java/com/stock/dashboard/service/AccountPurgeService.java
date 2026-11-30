package com.stock.dashboard.service;

import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.stock.dashboard.dao.InquiryDao;
import com.stock.dashboard.dao.RefreshTokenDao;
import com.stock.dashboard.dao.UserDao;
import com.stock.dashboard.dto.UserDto;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 탈퇴 후 복구 기간(14일)이 지난 회원의 개인정보를 파기한다(개인정보 보호법: 목적을 달성한 개인정보는 지체 없이 파기).
 * 회원 행과 관심종목·알림·토큰·포트폴리오·소셜 연동은 지우고, 채팅과 본인인증 사용 기록은 남기되 이메일·닉네임을 지운다.
 * 파기하면 같은 이메일로 다시 가입할 수 있다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AccountPurgeService {

    private final InquiryDao      inquiryDao;
    private final RefreshTokenDao refreshTokenDao;
    private final S3Service       s3Service;
    private final UserDao         userDao;

    public List<UserDto> findExpired() {
        return userDao.selectPurgeTargets();
    }

    /** 회원 한 명을 파기한다. 하나라도 실패하면 이 회원의 DB 변경은 모두 되돌린다. */
    @Transactional
    public void purge(UserDto user) {
        String imageUrl = userDao.findProfileImageUrl(user.getUserId());

        userDao.purgeWatchlist(user.getUserId());
        userDao.purgePriceAlerts(user.getUserId());
        refreshTokenDao.deleteByUserId(user.getUserId());
        inquiryDao.deleteByUserId(user.getUserId()); // FK CASCADE 로도 지워지지만 파기 순서를 분명히 한다
        userDao.anonymizeChatMessages(user.getEmail());
        userDao.clearCertificationEmail(user.getEmail());
        userDao.hardDeleteUser(user.getUserId());

        // 프로필 사진 삭제는 실패해도 DB 파기는 진행한다(사진 주소는 이미 DB 에서 사라져 아무도 연결할 수 없다).
        if (imageUrl != null && imageUrl.contains("amazonaws.com")) {
            try {
                s3Service.delete(imageUrl);
            } catch (Exception e) {
                log.warn("[파기] 프로필 사진 삭제 실패 userId={}: {}", user.getUserId(), e.getMessage());
            }
        }
        log.info("[파기] 탈퇴 회원 개인정보 파기 userId={}", user.getUserId());
    }
}
