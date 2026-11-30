package com.stock.dashboard.service;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Set;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import com.stock.dashboard.dao.InquiryDao;
import com.stock.dashboard.dao.UserDao;
import com.stock.dashboard.dto.InquiryDto;
import com.stock.dashboard.dto.UserDto;
import com.stock.dashboard.exception.BusinessException;

/** 1:1 문의. 사용자는 자기 문의만 쓰고 보며, 답변은 관리자(/api/admin/inquiries)만 단다. */
@Service
public class InquiryService {

    static final int TITLE_MAX = 100;
    static final int CONTENT_MAX = 2000;
    static final int MAX_PER_HOUR = 5;
    private static final Set<String> STATUSES = Set.of("OPEN", "ANSWERED");

    private final InquiryDao inquiryDao;
    private final UserDao userDao;
    private final RequestLimiter createLimiter;

    @Autowired
    public InquiryService(InquiryDao inquiryDao, UserDao userDao) {
        this(inquiryDao, userDao, Clock.systemUTC());
    }

    InquiryService(InquiryDao inquiryDao, UserDao userDao, Clock clock) {
        this.inquiryDao = inquiryDao;
        this.userDao = userDao;
        this.createLimiter = new RequestLimiter(MAX_PER_HOUR, Duration.ofHours(1), clock);
    }

    public InquiryDto create(String email, String title, String content) {
        String t = title == null ? "" : title.trim();
        String c = content == null ? "" : content.trim();
        if (!StringUtils.hasText(t) || t.length() > TITLE_MAX)
            throw new BusinessException("제목은 1~" + TITLE_MAX + "자로 입력해 주세요.");
        if (!StringUtils.hasText(c) || c.length() > CONTENT_MAX)
            throw new BusinessException("내용은 1~" + CONTENT_MAX + "자로 입력해 주세요.");
        UserDto user = requireUser(email);
        if (!createLimiter.tryAcquire(email))
            throw new BusinessException(HttpStatus.TOO_MANY_REQUESTS, "문의는 1시간에 " + MAX_PER_HOUR + "건까지 남길 수 있습니다.");

        InquiryDto dto = new InquiryDto();
        dto.setUserId(user.getUserId());
        dto.setTitle(t);
        dto.setContent(c);
        dto.setStatus("OPEN");
        inquiryDao.insertInquiry(dto);
        return dto;
    }

    public List<InquiryDto> mine(String email) {
        return inquiryDao.selectByUserId(requireUser(email).getUserId());
    }

    public List<InquiryDto> all(String status) {
        if (status != null && !STATUSES.contains(status))
            throw new BusinessException("상태는 OPEN 또는 ANSWERED 이어야 합니다.");
        return inquiryDao.selectAll(status);
    }

    public void answer(long inquiryId, String answer) {
        String a = answer == null ? "" : answer.trim();
        if (!StringUtils.hasText(a) || a.length() > CONTENT_MAX)
            throw new BusinessException("답변은 1~" + CONTENT_MAX + "자로 입력해 주세요.");
        if (inquiryDao.answer(inquiryId, a) == 0)
            throw new BusinessException(HttpStatus.NOT_FOUND, "문의를 찾을 수 없습니다.");
    }

    private UserDto requireUser(String email) {
        UserDto user = email == null ? null : userDao.findByEmail(email);
        if (user == null) throw new BusinessException(HttpStatus.UNAUTHORIZED, "로그인이 필요합니다.");
        return user;
    }
}
