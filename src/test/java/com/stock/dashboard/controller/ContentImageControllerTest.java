package com.stock.dashboard.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.stock.dashboard.security.JwtAuthFilter;
import com.stock.dashboard.service.CollectMonitorService;
import com.stock.dashboard.service.InquiryService;
import com.stock.dashboard.service.NoticeService;

/** 첨부 이미지: 같은 주소에 JSON 과 multipart 가 함께 오고, multipart 는 keepImageIds 가 없으면 기존 이미지를 모두 뺀다. */
@WebMvcTest(controllers = {AdminContentController.class, InquiryController.class})
@AutoConfigureMockMvc(addFilters = false)
@ActiveProfiles("test")
@DisplayName("문의·답변·공지 첨부 이미지 요청")
class ContentImageControllerTest {

    @Autowired private MockMvc mockMvc;

    @MockitoBean private NoticeService noticeService;
    @MockitoBean private InquiryService inquiryService;
    @MockitoBean private CollectMonitorService collectMonitorService;
    @MockitoBean private JwtAuthFilter jwtAuthFilter;

    private static final MockMultipartFile IMAGE = new MockMultipartFile("images", "a.png", "image/png", new byte[] {1});

    @Test
    @DisplayName("문의 작성(multipart): 제목·내용·카테고리 필드와 이미지 파일")
    void createInquiryWithImages() throws Exception {
        mockMvc.perform(multipart("/api/inquiries").file(IMAGE)
                        .param("title", "제목").param("content", "내용").param("category", "BUG"))
                .andExpect(status().isOk());
        verify(inquiryService).create(isNull(), eq("제목"), eq("내용"), eq("BUG"), argThat(l -> l.size() == 1));
    }

    @Test
    @DisplayName("답변(multipart): keepImageIds 를 안 보내면 빈 목록(모두 뺌), 보내면 그 ID 만 남김")
    void answerKeepList() throws Exception {
        mockMvc.perform(multipart("/api/admin/inquiries/5/answer").param("answer", "답"))
                .andExpect(status().isOk());
        verify(inquiryService).answer(eq(5L), eq("답"), eq(List.of()), any());

        mockMvc.perform(multipart("/api/admin/inquiries/6/answer").file(IMAGE)
                        .param("answer", "답").param("keepImageIds", "1", "2"))
                .andExpect(status().isOk());
        verify(inquiryService).answer(eq(6L), eq("답"), eq(List.of(1L, 2L)), argThat(l -> l.size() == 1));
    }

    @Test
    @DisplayName("답변(JSON): 예전 요청도 그대로 받고 이미지는 건드리지 않는다(null)")
    void answerJsonStillWorks() throws Exception {
        mockMvc.perform(post("/api/admin/inquiries/7/answer").contentType(MediaType.APPLICATION_JSON).content("{\"answer\":\"답\"}"))
                .andExpect(status().isOk());
        verify(inquiryService).answer(7L, "답", null, null);
    }

    @Test
    @DisplayName("공지 수정(PUT multipart): 남길 이미지 ID 와 새 파일")
    void updateNoticeWithImages() throws Exception {
        mockMvc.perform(multipart(HttpMethod.PUT, "/api/admin/notices/3").file(IMAGE)
                        .param("title", "제목").param("content", "내용").param("keepImageIds", "4"))
                .andExpect(status().isOk());
        verify(noticeService).update(eq(3L), eq("제목"), eq("내용"), isNull(), eq(List.of(4L)), argThat(l -> l.size() == 1));
    }
}
