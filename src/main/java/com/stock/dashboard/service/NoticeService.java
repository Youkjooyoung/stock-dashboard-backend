package com.stock.dashboard.service;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import com.stock.dashboard.dao.ImageDao;
import com.stock.dashboard.dao.NoticeDao;
import com.stock.dashboard.dao.UserDao;
import com.stock.dashboard.dto.NoticeDto;
import com.stock.dashboard.dto.StoredImageDto;
import com.stock.dashboard.dto.UserDto;
import com.stock.dashboard.exception.BusinessException;

import lombok.RequiredArgsConstructor;

/**
 * 공지사항. 읽기는 로그인 사용자 모두, 쓰기·수정·삭제는 관리자(/api/admin/notices)만.
 * source 가 SYSTEM 인 글은 자동화(RPA)가 관리자 API 로 올린 안내다. 공지에는 이미지를 첨부할 수 있다(AttachmentService).
 */
@Service
@RequiredArgsConstructor
public class NoticeService {

    static final int TITLE_MAX = 100;
    // 관리자 공지는 프론트 편집기(Tiptap)가 만든 HTML 이라 태그까지 길이에 들어간다(보이는 글자 5000자 + 서식). 컬럼은 TEXT.
    static final int CONTENT_MAX = 20000;
    // shortcut: 최근 200건만 내려준다. 글이 많아지면 서버 페이지네이션으로 바꾼다.
    static final int LIST_LIMIT = 200;
    private static final Set<String> SOURCES = Set.of("ADMIN", "SYSTEM");
    private static final String FOLDER = "notices";

    private final NoticeDao noticeDao;
    private final UserDao   userDao;
    private final ImageDao  imageDao;
    private final AttachmentService attachments;

    public List<NoticeDto> list() {
        List<NoticeDto> list = noticeDao.selectRecent(LIST_LIMIT);
        if (list.isEmpty()) return list;
        Map<Long, List<StoredImageDto>> byNotice = imageDao.selectNoticeImages(list.stream().map(NoticeDto::getNoticeId).toList())
                .stream().collect(Collectors.groupingBy(StoredImageDto::getOwnerId));
        for (NoticeDto n : list) n.setImages(attachments.toDtos(byNotice.getOrDefault(n.getNoticeId(), List.of())));
        return list;
    }

    @Transactional
    public NoticeDto create(String adminEmail, String title, String content, boolean pinned, String source, List<MultipartFile> images) {
        NoticeDto dto = build(title, content, pinned);
        String src = source == null ? "ADMIN" : source;
        if (!SOURCES.contains(src)) throw new BusinessException("작성 주체는 ADMIN 또는 SYSTEM 이어야 합니다.");
        dto.setSource(src);
        UserDto admin = adminEmail == null ? null : userDao.findByEmail(adminEmail);
        dto.setCreatedBy(admin == null ? null : (long) admin.getUserId());
        noticeDao.insertNotice(dto);
        for (String key : attachments.upload(images, FOLDER, 0)) imageDao.insertNoticeImage(dto.getNoticeId(), key);
        return dto;
    }

    /**
     * pinned 가 null 이면 고정 여부는 바꾸지 않는다.
     * keepImageIds 는 남길 이미지 ID 이고 null 이면 모두 남긴다. 뺀 이미지는 커밋 뒤 S3 에서 지운다.
     */
    @Transactional
    public void update(long noticeId, String title, String content, Boolean pinned, List<Long> keepImageIds, List<MultipartFile> images) {
        NoticeDto dto = build(title, content, Boolean.TRUE.equals(pinned));
        if (pinned == null) dto.setPinned(null);
        dto.setNoticeId(noticeId);
        if (noticeDao.updateNotice(dto) == 0) throw new BusinessException(HttpStatus.NOT_FOUND, "공지사항을 찾을 수 없습니다.");

        List<StoredImageDto> current = imageDao.selectNoticeImages(List.of(noticeId));
        List<StoredImageDto> removed = keepImageIds == null ? List.of()
                : current.stream().filter(i -> !keepImageIds.contains(i.getImageId())).toList();
        for (String key : attachments.upload(images, FOLDER, current.size() - removed.size())) imageDao.insertNoticeImage(noticeId, key);
        if (!removed.isEmpty()) {
            imageDao.deleteNoticeImages(removed.stream().map(StoredImageDto::getImageId).toList());
            attachments.deleteAfterCommit(removed.stream().map(StoredImageDto::getS3Key).toList());
        }
    }

    public void delete(long noticeId) {
        if (noticeDao.softDelete(noticeId) == 0) throw new BusinessException(HttpStatus.NOT_FOUND, "공지사항을 찾을 수 없습니다.");
    }

    private NoticeDto build(String title, String content, boolean pinned) {
        String t = title == null ? "" : title.trim();
        String c = content == null ? "" : content.trim();
        if (!StringUtils.hasText(t) || t.length() > TITLE_MAX)
            throw new BusinessException("제목은 1~" + TITLE_MAX + "자로 입력해 주십시오.");
        if (!StringUtils.hasText(c) || c.length() > CONTENT_MAX)
            throw new BusinessException("내용은 1~" + CONTENT_MAX + "자로 입력해 주십시오.");
        NoticeDto dto = new NoticeDto();
        dto.setTitle(t);
        dto.setContent(c);
        dto.setPinned(pinned ? "Y" : "N");
        return dto;
    }
}
