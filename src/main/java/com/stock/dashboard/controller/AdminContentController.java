package com.stock.dashboard.controller;

import java.util.List;
import java.util.Map;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import com.stock.dashboard.dto.CollectGapDto;
import com.stock.dashboard.dto.InquiryDto;
import com.stock.dashboard.dto.NoticeDto;
import com.stock.dashboard.service.CollectMonitorService;
import com.stock.dashboard.service.InquiryService;
import com.stock.dashboard.service.NoticeService;

import lombok.RequiredArgsConstructor;

/**
 * 관리자 공지사항 작성·1:1 문의 답변·수집 누락 점검(/api/admin/**, ADMIN 전용).
 * 자동화(RPA)도 관리자 인증으로 이 API 를 부른다: 공지는 source=SYSTEM 으로 올린다.
 */
@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
public class AdminContentController {

    private final NoticeService noticeService;
    private final InquiryService inquiryService;
    private final CollectMonitorService collectMonitorService;

    @PostMapping("/notices")
    public ResponseEntity<NoticeDto> createNotice(@AuthenticationPrincipal String email, @RequestBody Map<String, Object> body) {
        return ResponseEntity.ok(noticeService.create(email, str(body, "title"), str(body, "content"),
                Boolean.TRUE.equals(body.get("pinned")), str(body, "source"), null));
    }

    /** 이미지를 붙일 때: multipart/form-data 로 title·content·pinned 필드와 images 파일(0~3개). */
    @PostMapping(value = "/notices", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<NoticeDto> createNoticeWithImages(@AuthenticationPrincipal String email,
            @RequestParam(required = false) String title, @RequestParam(required = false) String content,
            @RequestParam(required = false) Boolean pinned,
            @RequestParam(value = "images", required = false) List<MultipartFile> images) {
        return ResponseEntity.ok(noticeService.create(email, title, content, Boolean.TRUE.equals(pinned), null, images));
    }

    @PutMapping("/notices/{noticeId}")
    public ResponseEntity<Map<String, String>> updateNotice(@PathVariable long noticeId, @RequestBody Map<String, Object> body) {
        // pinned 를 보내지 않으면 지금 값을 유지한다(제목·본문만 고치다 고정이 풀리던 문제).
        Boolean pinned = body.get("pinned") instanceof Boolean b ? b : null;
        noticeService.update(noticeId, str(body, "title"), str(body, "content"), pinned, null, null);
        return ResponseEntity.ok(Map.of("message", "공지사항을 수정했습니다."));
    }

    /**
     * 이미지까지 고칠 때: multipart/form-data. keepImageIds 는 남길 이미지 ID(여러 번 보낸다)이고,
     * 보내지 않으면 기존 이미지를 모두 뺀다(폼이 지금 남은 이미지 전체를 보낸다). images 는 새로 붙일 파일.
     */
    @PutMapping(value = "/notices/{noticeId}", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<Map<String, String>> updateNoticeWithImages(@PathVariable long noticeId,
            @RequestParam(required = false) String title, @RequestParam(required = false) String content,
            @RequestParam(required = false) Boolean pinned,
            @RequestParam(required = false) List<Long> keepImageIds,
            @RequestParam(value = "images", required = false) List<MultipartFile> images) {
        noticeService.update(noticeId, title, content, pinned, keepImageIds == null ? List.of() : keepImageIds, images);
        return ResponseEntity.ok(Map.of("message", "공지사항을 수정했습니다."));
    }

    @DeleteMapping("/notices/{noticeId}")
    public ResponseEntity<Map<String, String>> deleteNotice(@PathVariable long noticeId) {
        noticeService.delete(noticeId);
        return ResponseEntity.ok(Map.of("message", "공지사항을 삭제했습니다."));
    }

    @GetMapping("/inquiries")
    public ResponseEntity<List<InquiryDto>> inquiries(@RequestParam(required = false) String status,
                                                      @RequestParam(required = false) String category) {
        return ResponseEntity.ok(inquiryService.all(status, category));
    }

    @PostMapping("/inquiries/{inquiryId}/answer")
    public ResponseEntity<Map<String, String>> answer(@PathVariable long inquiryId, @RequestBody Map<String, String> body) {
        inquiryService.answer(inquiryId, body.get("answer"), null, null);
        return ResponseEntity.ok(Map.of("message", "답변을 저장했습니다."));
    }

    /** 이미지까지 저장할 때: multipart/form-data. keepImageIds 를 보내지 않으면 기존 답변 이미지를 모두 뺀다. */
    @PostMapping(value = "/inquiries/{inquiryId}/answer", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<Map<String, String>> answerWithImages(@PathVariable long inquiryId,
            @RequestParam(required = false) String answer,
            @RequestParam(required = false) List<Long> keepImageIds,
            @RequestParam(value = "images", required = false) List<MultipartFile> images) {
        inquiryService.answer(inquiryId, answer, keepImageIds == null ? List.of() : keepImageIds, images);
        return ResponseEntity.ok(Map.of("message", "답변을 저장했습니다."));
    }

    @GetMapping("/collect/gaps")
    public ResponseEntity<List<CollectGapDto>> collectGaps(@RequestParam(defaultValue = "30") int days) {
        return ResponseEntity.ok(collectMonitorService.gaps(days));
    }

    private static String str(Map<String, Object> body, String key) {
        Object v = body.get(key);
        return v instanceof String s ? s : null;
    }
}
