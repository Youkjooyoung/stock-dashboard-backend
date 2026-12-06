package com.stock.dashboard.service;

import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.stock.dashboard.dao.ImageDao;
import com.stock.dashboard.dao.UserDao;
import com.stock.dashboard.dao.UserSocialDao;
import com.stock.dashboard.dto.UserDto;
import com.stock.dashboard.dto.UserSocialDto;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 탈퇴 후 복구 기간(14일)이 지난 회원의 개인정보를 파기한다(개인정보 보호법: 목적을 달성한 개인정보는 지체 없이 파기).
 * 회원 행을 지우면 FK 가 나머지를 정리한다(docs/DB_SCHEMA.md).
 *   - ON DELETE CASCADE: 관심종목·포트폴리오·가격알림·리프레시토큰·소셜연동·문의·메일 링크 토큰
 *   - ON DELETE SET NULL: 채팅(내용은 남고 "탈퇴한 회원"으로 보임)·본인인증 사용 기록(IMP_UID 재사용 차단)·공지 작성자
 * 파기하면 같은 이메일로 다시 가입할 수 있다.
 * 가입하고 7일이 지나도 이메일 인증을 안 한 계정도 지운다(남의 이메일 선점 방지).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AccountPurgeService {

    private final S3Service s3Service;
    private final UserDao   userDao;
    private final ImageDao  imageDao;
    private final AttachmentService attachments;
    private final UserSocialDao userSocialDao;
    private final KakaoUnlinkClient kakaoUnlink;

    static final int UNVERIFIED_DAYS = 7;

    /** 이메일 인증을 끝내지 않은 오래된 가입 계정을 지운다. */
    public int purgeUnverified() {
        int deleted = userDao.deleteUnverifiedSignups(UNVERIFIED_DAYS);
        if (deleted > 0) log.info("[파기] 미인증 가입 계정 {}건 삭제", deleted);
        return deleted;
    }

    public List<UserDto> findExpired() {
        return userDao.selectPurgeTargets(IdentityService.RECOVERY_DAYS);
    }

    /** 회원 한 명을 파기한다. */
    @Transactional
    public void purge(UserDto user) {
        String imageUrl = userDao.findProfileImageUrl(user.getUserId());
        // 문의·답변 첨부 이미지도 개인정보다. 행은 CASCADE 로 지워지니 키를 먼저 읽어 둔다.
        List<String> inquiryImageKeys = imageDao.selectInquiryImageKeysByUser(user.getUserId());
        // 소셜 연동 행도 CASCADE 로 지워진다. 카카오 연결 끊기에 쓸 회원번호를 먼저 읽어 둔다.
        List<UserSocialDto> socialLinks = userSocialDao.selectByUserId(user.getUserId());
        // 목록을 읽은 뒤 복구된 회원은 지워지지 않는다(0행). 그때는 사진도 남긴다.
        if (userDao.hardDeleteUser(user.getUserId()) == 0) {
            log.info("[파기] 그사이 복구된 회원이라 건너뜀 userId={}", user.getUserId());
            return;
        }
        // 사진은 DB 파기가 커밋된 뒤에 지운다(커밋이 실패하면 살아 있는 계정의 사진이 사라지던 문제).
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                // 프로필 사진 삭제는 실패해도 파기는 끝난 것이다(사진 주소는 이미 DB 에서 사라져 아무도 연결할 수 없다).
                try {
                    s3Service.delete(imageUrl);
                } catch (Exception e) {
                    log.warn("[파기] 프로필 사진 삭제 실패 userId={}: {}", user.getUserId(), e.getMessage());
                }
                attachments.deleteQuietly(inquiryImageKeys);
                socialLinks.forEach(l -> kakaoUnlink.unlinkIfKakao(l.getProvider(), l.getProviderUserId()));
            }
        });
        log.info("[파기] 탈퇴 회원 개인정보 파기 userId={}", user.getUserId());
    }
}
