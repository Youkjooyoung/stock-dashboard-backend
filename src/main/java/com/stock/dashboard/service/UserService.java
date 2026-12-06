package com.stock.dashboard.service;

import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import com.stock.dashboard.validation.InputValidator;
import com.stock.dashboard.dao.StockDao;
import com.stock.dashboard.dao.UserDao;
import com.stock.dashboard.dao.UserSocialDao;
import com.stock.dashboard.dto.StockPriceDto;
import com.stock.dashboard.dto.UserDto;
import com.stock.dashboard.dto.UserSocialDto;
import com.stock.dashboard.exception.BusinessException;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/** 로그인한 사용자의 프로필·닉네임·관심종목·소셜 연동 목록. */
@Slf4j
@Service
@RequiredArgsConstructor
public class UserService {

    private final InputValidator validator;
    private final StockDao       stockDao;
    private final UserDao        userDao;
    private final UserSocialDao  userSocialDao;
    private final S3Service      s3Service;
    private final KakaoUnlinkClient kakaoUnlink;

    private static final long MAX_PROFILE_IMAGE_BYTES = 5L * 1024 * 1024;

    public void addWatchlist(String email, int itemId) {
        userDao.insertWatchlist(getUser(email).getUserId(), itemId);
    }

    /** AI 분석에 반영할 투자 성향: SHORT(단기) / LONG(장기) / STABLE(안정형), 없으면 null */
    private static final java.util.Set<String> INVEST_STYLES = java.util.Set.of("SHORT", "LONG", "STABLE");

    public String getInvestStyle(String email) {
        return userDao.findInvestStyle(email);
    }

    public void updateInvestStyle(String email, String investStyle) {
        if (investStyle != null && !INVEST_STYLES.contains(investStyle))
            throw new BusinessException("투자 성향을 다시 선택해 주십시오.");
        userDao.updateInvestStyle(email, investStyle);
    }

    /** 형식부터 본다. 형식이 틀린 닉네임에 "사용 가능"을 주면 저장할 때서야 400 이 났다. */
    public boolean checkNicknameExists(String nickname) {
        validator.validateNickname(nickname);
        return userDao.checkNicknameExists(nickname) > 0;
    }

    public List<UserSocialDto> getSocialLinks(String email) {
        return userSocialDao.selectByUserId(getUser(email).getUserId());
    }

    public Map<String, String> getUserInfo(String email) {
        UserDto user = getUser(email);
        Map<String, String> info = new HashMap<>();

        info.put("email", user.getEmail());
        info.put("nickname", user.getNickname());

        String dateStr = "";
        if (user.getCreatedAt() != null) {
            dateStr = new SimpleDateFormat("yyyy-MM-dd").format(user.getCreatedAt());
        }
        info.put("createdAt", dateStr);

        String profileImageUrl = userDao.findProfileImageUrl(user.getUserId());
        info.put("profileImageUrl", profileImageUrl != null ? profileImageUrl : "");

        return info;
    }

    public List<Integer> getWatchlist(String email) {
        return userDao.selectWatchlist(getUser(email).getUserId());
    }

    public List<StockPriceDto> getWatchlistDetail(String email) {
        List<Integer> itemIds = userDao.selectWatchlist(getUser(email).getUserId());
        if (itemIds.isEmpty()) return new ArrayList<>();
        return stockDao.selectLatestPricesByItemIds(itemIds);
    }

    public void updateNickname(String email, String nickname) {
        validator.validateNickname(nickname);
        UserDto user = getUser(email);
        // DB 비교는 대소문자를 가리지 않는다. 내 닉네임의 대소문자만 바꾸는 것은 중복이 아니다.
        if (!nickname.equalsIgnoreCase(user.getNickname()) && checkNicknameExists(nickname))
            throw new BusinessException(HttpStatus.CONFLICT, "이미 사용 중인 닉네임입니다.");
        user.setNickname(nickname);
        userDao.updateNickname(user);
    }

    public void removeWatchlist(String email, int itemId) {
        userDao.deleteWatchlist(getUser(email).getUserId(), itemId);
    }

    public void unlinkSocial(String email, String provider) {
        UserDto user = getUser(email);
        String target = provider.toUpperCase();
        // 메일 인증을 안 한 회원은 비밀번호로 들어올 수 없다. 마지막 소셜 연동까지 끊으면 다시 들어올 방법이 없었다
        // (본인인증으로 NAME 이 채워진 미인증 회원은 소셜 로그인도 "메일 인증 먼저"로 막힌다).
        List<UserSocialDto> links = userSocialDao.selectByUserId(user.getUserId());
        boolean hasOtherLogin = "Y".equals(user.getEmailVerified())
                || links.stream().anyMatch(s -> !target.equals(s.getProvider()));
        if (!hasOtherLogin)
            throw new BusinessException(HttpStatus.CONFLICT, "다른 로그인 수단이 없어 해제할 수 없습니다. "
                    + ("KAKAO".equals(target) ? "구글을" : "카카오를") + " 먼저 연동하거나 이메일 인증을 마친 뒤 해제해 주십시오.");
        userSocialDao.deleteSocial(user.getUserId(), target);
        links.stream().filter(s -> target.equals(s.getProvider()))
                .forEach(s -> kakaoUnlink.unlinkIfKakao(s.getProvider(), s.getProviderUserId()));
    }

    public long getUserId(String email) {
        return getUser(email).getUserId();
    }

    public UserDto getUser(String email) {
        UserDto user = email != null ? userDao.findByEmail(email) : null;
        if (user == null) throw new BusinessException(HttpStatus.UNAUTHORIZED, "사용자 정보를 찾을 수 없습니다. 다시 로그인해 주십시오.");
        return user;
    }

    /** 프로필 이미지를 S3 에 올리고, 예전 S3 이미지는 지운다. 새 이미지 주소를 돌려준다. */
    public String updateProfileImage(Long userId, MultipartFile file) throws IOException {
        ImageType type = validateImageFile(file);
        String currentImageUrl = userDao.findProfileImageUrl(userId);
        // 새 이미지를 먼저 올리고 DB 를 바꾼 뒤 예전 이미지를 지운다(올리기가 실패해도 예전 이미지가 남도록).
        String newImageUrl = s3Service.upload(file, "profiles", type.ext(), type.contentType());
        if (userDao.updateProfileImageUrl(userId, newImageUrl, currentImageUrl) == 0) {
            s3Service.delete(newImageUrl);
            throw new BusinessException(HttpStatus.CONFLICT, "다른 요청이 먼저 사진을 바꿨습니다. 다시 시도해 주십시오.");
        }
        // 새 사진은 이미 저장됐다. 예전 사진 삭제가 실패해도 500 으로 돌려주지 않는다(재시도하면 고아 파일만 늘었다).
        try {
            s3Service.delete(currentImageUrl);
        } catch (Exception e) {
            log.warn("[프로필] 예전 사진 삭제 실패 userId={}: {}", userId, e.getMessage());
        }
        return newImageUrl;
    }

    record ImageType(String ext, String contentType) {}

    /**
     * 파일 앞부분(시그니처)으로 PNG·JPEG·GIF·WEBP 인지 확인한다. 브라우저가 보낸 Content-Type·파일명은 믿지 않는다.
     * SVG 는 스크립트를 담을 수 있어 받지 않는다. 문의·공지 첨부 이미지(AttachmentService)도 같은 검사를 쓴다.
     */
    static ImageType validateImageFile(MultipartFile file) throws IOException {
        if (file == null || file.isEmpty()) {
            throw new BusinessException("이미지 파일이 없습니다.");
        }
        if (file.getSize() > MAX_PROFILE_IMAGE_BYTES) {
            throw new BusinessException("파일은 5MB까지 올릴 수 있습니다.");
        }
        byte[] h;
        try (var in = file.getInputStream()) {
            h = in.readNBytes(12);
        }
        if (h.length >= 8 && (h[0] & 0xFF) == 0x89 && h[1] == 'P' && h[2] == 'N' && h[3] == 'G')
            return new ImageType(".png", "image/png");
        if (h.length >= 3 && (h[0] & 0xFF) == 0xFF && (h[1] & 0xFF) == 0xD8 && (h[2] & 0xFF) == 0xFF)
            return new ImageType(".jpg", "image/jpeg");
        if (h.length >= 6 && h[0] == 'G' && h[1] == 'I' && h[2] == 'F' && h[3] == '8')
            return new ImageType(".gif", "image/gif");
        if (h.length >= 12 && h[0] == 'R' && h[1] == 'I' && h[2] == 'F' && h[3] == 'F'
                && h[8] == 'W' && h[9] == 'E' && h[10] == 'B' && h[11] == 'P')
            return new ImageType(".webp", "image/webp");
        throw new BusinessException("PNG·JPG·GIF·WEBP 이미지만 올릴 수 있습니다.");
    }
}
