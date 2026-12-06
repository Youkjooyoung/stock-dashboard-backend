package com.stock.dashboard.service;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import com.stock.dashboard.dao.ImageDao;
import com.stock.dashboard.dao.InquiryDao;
import com.stock.dashboard.dao.UserDao;
import com.stock.dashboard.dto.InquiryDto;
import com.stock.dashboard.dto.StoredImageDto;
import com.stock.dashboard.dto.UserDto;
import com.stock.dashboard.exception.BusinessException;

import lombok.extern.slf4j.Slf4j;

/**
 * 1:1 문의. 사용자는 자기 문의만 쓰고 보며, 답변은 관리자(/api/admin/inquiries)만 단다. 답변하면 작성자에게 메일로 알린다.
 * 문의와 답변에는 이미지를 첨부할 수 있다(AttachmentService).
 */
@Slf4j
@Service
public class InquiryService {

    static final int TITLE_MAX = 100;
    static final int CONTENT_MAX = 2000;
    static final int MAX_PER_HOUR = 5;
    private static final Set<String> STATUSES = Set.of("OPEN", "ANSWERED");
    static final Set<String> CATEGORIES = Set.of("ACCOUNT", "MARKET", "AI", "PORTFOLIO", "BUG", "ETC");
    private static final String QUESTION = "QUESTION";
    private static final String ANSWER = "ANSWER";
    private static final String FOLDER = "inquiries";

    private final InquiryDao inquiryDao;
    private final UserDao userDao;
    private final EmailService emailService;
    private final ImageDao imageDao;
    private final AttachmentService attachments;
    private final RequestLimiter createLimiter;
    // 답변을 고쳐 다시 저장할 때마다 메일이 가지 않게, 문의 하나당 1시간에 한 번만 알린다(키는 실제 문의 ID).
    private final RequestLimiter notifyLimiter;

    @Autowired
    public InquiryService(InquiryDao inquiryDao, UserDao userDao, EmailService emailService,
                          ImageDao imageDao, AttachmentService attachments) {
        this(inquiryDao, userDao, emailService, imageDao, attachments, Clock.systemUTC());
    }

    InquiryService(InquiryDao inquiryDao, UserDao userDao, EmailService emailService,
                   ImageDao imageDao, AttachmentService attachments, Clock clock) {
        this.inquiryDao = inquiryDao;
        this.userDao = userDao;
        this.emailService = emailService;
        this.imageDao = imageDao;
        this.attachments = attachments;
        this.createLimiter = new RequestLimiter(MAX_PER_HOUR, Duration.ofHours(1), clock);
        this.notifyLimiter = new RequestLimiter(1, Duration.ofHours(1), clock);
    }

    /** category 가 없으면 기타(ETC). images 는 없어도 된다. */
    @Transactional
    public InquiryDto create(String email, String title, String content, String category, List<MultipartFile> images) {
        String cat = category == null || category.isBlank() ? "ETC" : category;
        if (!CATEGORIES.contains(cat))
            throw new BusinessException("문의 종류를 다시 선택해 주십시오.");
        String t = title == null ? "" : title.trim();
        String c = content == null ? "" : content.trim();
        if (!StringUtils.hasText(t) || t.length() > TITLE_MAX)
            throw new BusinessException("제목은 1~" + TITLE_MAX + "자로 입력해 주십시오.");
        if (!StringUtils.hasText(c) || c.length() > CONTENT_MAX)
            throw new BusinessException("내용은 1~" + CONTENT_MAX + "자로 입력해 주십시오.");
        UserDto user = requireUser(email);
        if (!createLimiter.tryAcquire(email))
            throw new BusinessException(HttpStatus.TOO_MANY_REQUESTS, "문의는 1시간에 " + MAX_PER_HOUR + "건까지 남길 수 있습니다.");

        InquiryDto dto = new InquiryDto();
        dto.setUserId(user.getUserId());
        dto.setCategory(cat);
        dto.setTitle(t);
        dto.setContent(c);
        dto.setStatus("OPEN");
        try {
            inquiryDao.insertInquiry(dto);
            for (String key : attachments.upload(images, FOLDER, 0))
                imageDao.insertInquiryImage(dto.getInquiryId(), QUESTION, key);
        } catch (RuntimeException e) {
            // 이미지 형식·크기 오류 등으로 저장되지 않은 문의는 1시간 한도에 넣지 않는다.
            createLimiter.release(email);
            throw e;
        }
        return dto;
    }

    public List<InquiryDto> mine(String email) {
        return withImages(inquiryDao.selectByUserId(requireUser(email).getUserId()));
    }

    public List<InquiryDto> all(String status, String category) {
        if (status != null && !STATUSES.contains(status))
            throw new BusinessException("상태는 OPEN 또는 ANSWERED 이어야 합니다.");
        if (category != null && !CATEGORIES.contains(category))
            throw new BusinessException("문의 종류가 올바르지 않습니다.");
        return withImages(inquiryDao.selectAll(status, category));
    }

    /**
     * 답변을 저장한다. keepImageIds 는 남길 답변 이미지 ID 이고, null 이면 지금 이미지를 모두 남긴다.
     * 남기지 않은 이미지는 DB 에서 빼고 커밋 뒤 S3 에서 지운다. images 는 새로 붙일 파일이다.
     */
    @Transactional
    public void answer(long inquiryId, String answer, List<Long> keepImageIds, List<MultipartFile> images) {
        String a = answer == null ? "" : answer.trim();
        if (!StringUtils.hasText(a) || a.length() > CONTENT_MAX)
            throw new BusinessException("답변은 1~" + CONTENT_MAX + "자로 입력해 주십시오.");
        if (inquiryDao.answer(inquiryId, a) == 0)
            throw new BusinessException(HttpStatus.NOT_FOUND, "문의를 찾을 수 없습니다.");

        List<StoredImageDto> current = imageDao.selectInquiryImages(List.of(inquiryId)).stream()
                .filter(i -> ANSWER.equals(i.getKind())).toList();
        List<StoredImageDto> removed = keepImageIds == null ? List.of()
                : current.stream().filter(i -> !keepImageIds.contains(i.getImageId())).toList();
        for (String key : attachments.upload(images, FOLDER, current.size() - removed.size()))
            imageDao.insertInquiryImage(inquiryId, ANSWER, key);
        if (!removed.isEmpty()) {
            imageDao.deleteInquiryImages(removed.stream().map(StoredImageDto::getImageId).toList());
            attachments.deleteAfterCommit(removed.stream().map(StoredImageDto::getS3Key).toList());
        }
        // 메일은 커밋 뒤에 보낸다(메일 서버를 기다리는 동안 DB 연결을 잡지 않고, 롤백된 답변을 알리지 않게).
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    notifyAnswered(inquiryId);
                }
            });
        } else {
            notifyAnswered(inquiryId);
        }
    }

    // 문의 목록의 이미지를 한 번에 읽어 문의·답변 이미지로 나눠 붙인다.
    private List<InquiryDto> withImages(List<InquiryDto> list) {
        if (list.isEmpty()) return list;
        Map<Long, List<StoredImageDto>> byInquiry = imageDao.selectInquiryImages(list.stream().map(InquiryDto::getInquiryId).toList())
                .stream().collect(Collectors.groupingBy(StoredImageDto::getOwnerId));
        for (InquiryDto q : list) {
            List<StoredImageDto> rows = byInquiry.getOrDefault(q.getInquiryId(), List.of());
            q.setImages(attachments.toDtos(rows.stream().filter(i -> QUESTION.equals(i.getKind())).toList()));
            q.setAnswerImages(attachments.toDtos(rows.stream().filter(i -> ANSWER.equals(i.getKind())).toList()));
        }
        return list;
    }

    // 메일이 실패해도 답변은 이미 저장됐으므로 경고만 남긴다.
    private void notifyAnswered(long inquiryId) {
        InquiryDto inquiry = inquiryDao.selectWithEmail(inquiryId);
        if (inquiry == null || !StringUtils.hasText(inquiry.getUserEmail())
                || EmailService.isAutoGeneratedEmail(inquiry.getUserEmail())) return;
        if (!notifyLimiter.tryAcquire(String.valueOf(inquiryId))) return;
        try {
            emailService.sendInquiryAnsweredEmail(inquiry.getUserEmail(), inquiry.getTitle());
        } catch (Exception e) {
            notifyLimiter.release(String.valueOf(inquiryId)); // 다음 답변 저장 때 다시 보낼 수 있게
            log.warn("[문의] 답변 알림 메일 발송 실패: inquiryId={}, {}", inquiryId, e.getMessage());
        }
    }

    private UserDto requireUser(String email) {
        UserDto user = email == null ? null : userDao.findByEmail(email);
        if (user == null) throw new BusinessException(HttpStatus.UNAUTHORIZED, "로그인이 필요합니다.");
        return user;
    }
}
