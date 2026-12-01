package com.stock.dashboard.service;

import java.util.List;
import java.util.Set;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import com.stock.dashboard.dao.NoticeDao;
import com.stock.dashboard.dao.UserDao;
import com.stock.dashboard.dto.NoticeDto;
import com.stock.dashboard.dto.UserDto;
import com.stock.dashboard.exception.BusinessException;

import lombok.RequiredArgsConstructor;

/**
 * 공지사항. 읽기는 로그인 사용자 모두, 쓰기·수정·삭제는 관리자(/api/admin/notices)만.
 * source 가 SYSTEM 인 글은 자동화(RPA)가 관리자 API 로 올린 안내다.
 */
@Service
@RequiredArgsConstructor
public class NoticeService {

    static final int TITLE_MAX = 100;
    static final int CONTENT_MAX = 5000;
    // shortcut: 최근 200건만 내려준다. 글이 많아지면 서버 페이지네이션으로 바꾼다.
    static final int LIST_LIMIT = 200;
    private static final Set<String> SOURCES = Set.of("ADMIN", "SYSTEM");

    private final NoticeDao noticeDao;
    private final UserDao   userDao;

    public List<NoticeDto> list() {
        return noticeDao.selectRecent(LIST_LIMIT);
    }

    public NoticeDto get(long noticeId) {
        NoticeDto notice = noticeDao.selectById(noticeId);
        if (notice == null) throw new BusinessException(HttpStatus.NOT_FOUND, "공지사항을 찾을 수 없습니다.");
        return notice;
    }

    public NoticeDto create(String adminEmail, String title, String content, boolean pinned, String source) {
        NoticeDto dto = build(title, content, pinned);
        String src = source == null ? "ADMIN" : source;
        if (!SOURCES.contains(src)) throw new BusinessException("작성 주체는 ADMIN 또는 SYSTEM 이어야 합니다.");
        dto.setSource(src);
        UserDto admin = adminEmail == null ? null : userDao.findByEmail(adminEmail);
        dto.setCreatedBy(admin == null ? null : (long) admin.getUserId());
        noticeDao.insertNotice(dto);
        return dto;
    }

    public void update(long noticeId, String title, String content, boolean pinned) {
        NoticeDto dto = build(title, content, pinned);
        dto.setNoticeId(noticeId);
        if (noticeDao.updateNotice(dto) == 0) throw new BusinessException(HttpStatus.NOT_FOUND, "공지사항을 찾을 수 없습니다.");
    }

    public void delete(long noticeId) {
        if (noticeDao.softDelete(noticeId) == 0) throw new BusinessException(HttpStatus.NOT_FOUND, "공지사항을 찾을 수 없습니다.");
    }

    private NoticeDto build(String title, String content, boolean pinned) {
        String t = title == null ? "" : title.trim();
        String c = content == null ? "" : content.trim();
        if (!StringUtils.hasText(t) || t.length() > TITLE_MAX)
            throw new BusinessException("제목은 1~" + TITLE_MAX + "자로 입력해 주세요.");
        if (!StringUtils.hasText(c) || c.length() > CONTENT_MAX)
            throw new BusinessException("내용은 1~" + CONTENT_MAX + "자로 입력해 주세요.");
        NoticeDto dto = new NoticeDto();
        dto.setTitle(t);
        dto.setContent(c);
        dto.setPinned(pinned ? "Y" : "N");
        return dto;
    }
}
