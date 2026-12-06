package com.stock.dashboard.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import com.stock.dashboard.dao.ImageDao;
import com.stock.dashboard.dao.InquiryDao;
import com.stock.dashboard.dao.NoticeDao;
import com.stock.dashboard.dao.StockDao;
import com.stock.dashboard.dao.UserDao;
import com.stock.dashboard.dto.AiUsageDto;
import com.stock.dashboard.dto.CollectGapDto;
import com.stock.dashboard.dto.InquiryDto;
import com.stock.dashboard.dto.ImageDto;
import com.stock.dashboard.dto.NoticeDto;
import com.stock.dashboard.dto.StoredImageDto;
import com.stock.dashboard.dto.UserDto;
import com.stock.dashboard.exception.BusinessException;

@DisplayName("공지사항·1:1 문의·투자 성향·수집 누락 점검")
class NoticeInquiryServiceTest {

    private static UserDto user(int id) {
        UserDto u = new UserDto();
        u.setUserId(id);
        return u;
    }

    @Test
    @DisplayName("공지: 제목·내용을 다듬어 저장하고, 빈 제목·허용 밖 작성 주체는 거부")
    void noticeValidation() {
        NoticeDao dao = mock(NoticeDao.class);
        NoticeService service = new NoticeService(dao, mock(UserDao.class), mock(ImageDao.class), mock(AttachmentService.class));

        NoticeDto saved = service.create("admin", "  점검 안내 ", "내용", true, null, null);
        assertThat(saved.getTitle()).isEqualTo("점검 안내");
        assertThat(saved.getPinned()).isEqualTo("Y");
        assertThat(saved.getSource()).isEqualTo("ADMIN");
        assertThat(service.create("admin", "자동", "수집 완료", false, "SYSTEM", null).getSource()).isEqualTo("SYSTEM");

        assertThatThrownBy(() -> service.create("admin", " ", "내용", false, null, null)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.create("admin", "제목", "내용", false, "HACKER", null)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.create("admin", "제목", "가".repeat(NoticeService.CONTENT_MAX + 1), false, null, null))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("공지: 없는 글 수정·삭제는 404")
    void noticeNotFound() {
        NoticeDao dao = mock(NoticeDao.class);
        when(dao.updateNotice(any())).thenReturn(0);
        when(dao.softDelete(anyLong())).thenReturn(0);
        NoticeService service = new NoticeService(dao, mock(UserDao.class), mock(ImageDao.class), mock(AttachmentService.class));
        assertThatThrownBy(() -> service.update(1L, "제목", "내용", false, null, null)).hasMessageContaining("찾을 수 없");
        assertThatThrownBy(() -> service.delete(1L)).hasMessageContaining("찾을 수 없");
    }

    @Test
    @DisplayName("문의: 본인 계정으로만 쓰고 보며, 1시간 5건을 넘으면 429")
    void inquiryOwnershipAndLimit() {
        InquiryDao inquiryDao = mock(InquiryDao.class);
        UserDao userDao = mock(UserDao.class);
        when(userDao.findByEmail("me@test.com")).thenReturn(user(7));
        Clock clock = Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC);
        InquiryService service = new InquiryService(inquiryDao, userDao, mock(EmailService.class), mock(ImageDao.class), mock(AttachmentService.class), clock);

        for (int i = 0; i < InquiryService.MAX_PER_HOUR; i++) service.create("me@test.com", "제목", "내용", null, null);
        assertThatThrownBy(() -> service.create("me@test.com", "제목", "내용", null, null)).hasMessageContaining("1시간에");

        service.mine("me@test.com");
        verify(inquiryDao).selectByUserId(7);

        assertThatThrownBy(() -> service.create(null, "제목", "내용", null, null)).hasMessageContaining("로그인");
        assertThatThrownBy(() -> service.create("me@test.com", "", "내용", null, null)).isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("문의: 이미지 검사에 걸려 저장되지 않은 문의는 1시간 한도에서 빠진다")
    void inquiryLimitReleasedOnFailedUpload() {
        UserDao userDao = mock(UserDao.class);
        when(userDao.findByEmail("me@test.com")).thenReturn(user(7));
        AttachmentService attachments = mock(AttachmentService.class);
        when(attachments.upload(any(), any(), anyInt())).thenThrow(new BusinessException("이미지 형식이 아닙니다."));
        InquiryService service = new InquiryService(mock(InquiryDao.class), userDao, mock(EmailService.class), mock(ImageDao.class), attachments,
                Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC));

        for (int i = 0; i <= InquiryService.MAX_PER_HOUR; i++)
            assertThatThrownBy(() -> service.create("me@test.com", "제목", "내용", null, null)).hasMessageContaining("이미지 형식");
    }

    @Test
    @DisplayName("문의: 답변은 비어 있으면 거부, 상태 필터는 허용 값만")
    void inquiryAnswer() {
        InquiryDao inquiryDao = mock(InquiryDao.class);
        when(inquiryDao.answer(eq(3L), anyString())).thenReturn(1);
        InquiryService service = new InquiryService(inquiryDao, mock(UserDao.class), mock(EmailService.class), mock(ImageDao.class), mock(AttachmentService.class));

        service.answer(3L, " 확인했습니다 ", null, null);
        ArgumentCaptor<String> answer = ArgumentCaptor.forClass(String.class);
        verify(inquiryDao).answer(eq(3L), answer.capture());
        assertThat(answer.getValue()).isEqualTo("확인했습니다");

        assertThatThrownBy(() -> service.answer(3L, " ", null, null)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.all("DROP", null)).isInstanceOf(BusinessException.class);
        service.all(null, null);
        verify(inquiryDao).selectAll(null, null);
    }

    @Test
    @DisplayName("문의 답변 메일: 작성자에게 보내고, 소셜 자동 주소엔 안 보내며, 메일이 실패해도 답변은 성공")
    void inquiryAnswerMail() throws Exception {
        InquiryDao inquiryDao = mock(InquiryDao.class);
        EmailService email = mock(EmailService.class);
        when(inquiryDao.answer(anyLong(), anyString())).thenReturn(1);
        when(inquiryDao.selectWithEmail(1L)).thenReturn(inquiry("me@test.com", "로그인 문의"));
        when(inquiryDao.selectWithEmail(2L)).thenReturn(inquiry("kakao_123@kakao.com", "제목"));
        InquiryService service = new InquiryService(inquiryDao, mock(UserDao.class), email, mock(ImageDao.class), mock(AttachmentService.class));

        service.answer(1L, "답변", null, null);
        verify(email).sendInquiryAnsweredEmail("me@test.com", "로그인 문의");

        service.answer(2L, "답변", null, null);
        verify(email, never()).sendInquiryAnsweredEmail(eq("kakao_123@kakao.com"), anyString());

        doThrow(new RuntimeException("resend down")).when(email).sendInquiryAnsweredEmail(anyString(), anyString());
        service.answer(1L, "답변", null, null);
        verify(inquiryDao, times(3)).answer(anyLong(), anyString());
    }

    private static InquiryDto inquiry(String email, String title) {
        InquiryDto dto = new InquiryDto();
        dto.setUserEmail(email);
        dto.setTitle(title);
        return dto;
    }

    @Test
    @DisplayName("투자 성향: 허용 값과 null(해제)만 저장")
    void investStyle() {
        UserDao userDao = mock(UserDao.class);
        UserService service = new UserService(null, mock(StockDao.class), userDao, null, null, null);
        service.updateInvestStyle("me@test.com", "LONG");
        service.updateInvestStyle("me@test.com", null);
        verify(userDao).updateInvestStyle("me@test.com", "LONG");
        verify(userDao).updateInvestStyle("me@test.com", null);
        assertThatThrownBy(() -> service.updateInvestStyle("me@test.com", "YOLO")).isInstanceOf(BusinessException.class);
        verify(userDao, never()).updateInvestStyle("me@test.com", "YOLO");
    }

    @Test
    @DisplayName("수집 누락: 평일만 보고, 0건이거나 최대의 90% 미만이면 누락")
    void collectGaps() {
        // 2026-12-01(화) 기준 최근 7일: 11/30(월) 11/27(금) 11/26 11/25 11/24
        Map<String, Long> counts = Map.of("20261130", 2800L, "20261127", 2830L, "20261126", 2000L, "20261124", 2836L);
        List<CollectGapDto> rows = CollectMonitorService.computeGaps(counts, LocalDate.of(2026, 12, 1), 7);

        assertThat(rows).extracting(CollectGapDto::basDt)
                .containsExactly("20261130", "20261127", "20261126", "20261125", "20261124");
        assertThat(rows).extracting(CollectGapDto::missing).containsExactly(false, false, true, true, false);

        StockDao stockDao = mock(StockDao.class);
        assertThatThrownBy(() -> new CollectMonitorService(stockDao).gaps(3)).isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("AI 사용량: 사용 횟수와 한도를 돌려준다")
    void aiUsage() {
        AiUsageLimiter limiter = new AiUsageLimiter(20, Clock.systemUTC());
        limiter.acquire("me@test.com");
        assertThat(limiter.usage("me@test.com")).isEqualTo(new AiUsageDto(1, 20, 60));
    }

    private static StoredImageDto image(long id, long owner, String kind) {
        StoredImageDto i = new StoredImageDto();
        i.setImageId(id);
        i.setOwnerId(owner);
        i.setKind(kind);
        i.setS3Key("inquiries/" + id + ".png");
        return i;
    }

    @Test
    @DisplayName("문의 카테고리: 비우면 기타(ETC), 허용 목록 밖이면 거부. 관리자 필터도 허용 값만")
    void inquiryCategory() {
        InquiryDao inquiryDao = mock(InquiryDao.class);
        UserDao userDao = mock(UserDao.class);
        when(userDao.findByEmail("me@test.com")).thenReturn(user(7));
        InquiryService service = new InquiryService(inquiryDao, userDao, mock(EmailService.class), mock(ImageDao.class), mock(AttachmentService.class));

        assertThat(service.create("me@test.com", "제목", "내용", null, null).getCategory()).isEqualTo("ETC");
        assertThat(service.create("me@test.com", "제목", "내용", "BUG", null).getCategory()).isEqualTo("BUG");
        assertThatThrownBy(() -> service.create("me@test.com", "제목", "내용", "HACK", null)).hasMessageContaining("문의 종류");
        assertThatThrownBy(() -> service.all(null, "HACK")).isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("답변 수정: 남기지 않은 답변 이미지만 DB 에서 빼고 커밋 뒤 S3 에서 지운다. 문의 이미지는 건드리지 않는다")
    void answerKeepsSelectedImages() {
        InquiryDao inquiryDao = mock(InquiryDao.class);
        ImageDao imageDao = mock(ImageDao.class);
        AttachmentService attachments = mock(AttachmentService.class);
        when(inquiryDao.answer(eq(3L), anyString())).thenReturn(1);
        when(imageDao.selectInquiryImages(List.of(3L))).thenReturn(List.of(
                image(10, 3, "ANSWER"), image(11, 3, "ANSWER"), image(12, 3, "QUESTION")));
        when(attachments.upload(any(), eq("inquiries"), eq(1))).thenReturn(List.of("inquiries/new.png"));
        InquiryService service = new InquiryService(inquiryDao, mock(UserDao.class), mock(EmailService.class), imageDao, attachments);

        service.answer(3L, "답변", List.of(10L), List.of());

        verify(imageDao).insertInquiryImage(3L, "ANSWER", "inquiries/new.png");
        verify(imageDao).deleteInquiryImages(List.of(11L));
        verify(attachments).deleteAfterCommit(List.of("inquiries/11.png"));
    }

    @Test
    @DisplayName("답변 JSON 저장(keepImageIds 없음)은 기존 답변 이미지를 그대로 둔다")
    void answerWithoutKeepListKeepsAll() {
        InquiryDao inquiryDao = mock(InquiryDao.class);
        ImageDao imageDao = mock(ImageDao.class);
        when(inquiryDao.answer(eq(3L), anyString())).thenReturn(1);
        when(imageDao.selectInquiryImages(List.of(3L))).thenReturn(List.of(image(10, 3, "ANSWER")));
        InquiryService service = new InquiryService(inquiryDao, mock(UserDao.class), mock(EmailService.class), imageDao, mock(AttachmentService.class));

        service.answer(3L, "답변", null, null);
        verify(imageDao, never()).deleteInquiryImages(any());
    }

    @Test
    @DisplayName("내 문의 목록: 이미지를 한 번에 읽어 문의 이미지와 답변 이미지로 나눠 붙인다")
    void mineSplitsImages() {
        InquiryDao inquiryDao = mock(InquiryDao.class);
        UserDao userDao = mock(UserDao.class);
        ImageDao imageDao = mock(ImageDao.class);
        AttachmentService attachments = mock(AttachmentService.class);
        when(userDao.findByEmail("me@test.com")).thenReturn(user(7));
        InquiryDto q = new InquiryDto();
        q.setInquiryId(3L);
        when(inquiryDao.selectByUserId(7)).thenReturn(List.of(q));
        StoredImageDto question = image(12, 3, "QUESTION");
        StoredImageDto answer = image(10, 3, "ANSWER");
        when(imageDao.selectInquiryImages(List.of(3L))).thenReturn(List.of(answer, question));
        when(attachments.toDtos(List.of(question))).thenReturn(List.of(new ImageDto(12, "q-url")));
        when(attachments.toDtos(List.of(answer))).thenReturn(List.of(new ImageDto(10, "a-url")));
        InquiryService service = new InquiryService(inquiryDao, userDao, mock(EmailService.class), imageDao, attachments);

        InquiryDto loaded = service.mine("me@test.com").get(0);
        assertThat(loaded.getImages()).extracting(ImageDto::url).containsExactly("q-url");
        assertThat(loaded.getAnswerImages()).extracting(ImageDto::url).containsExactly("a-url");
    }
}
