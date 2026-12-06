package com.stock.dashboard.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.security.Principal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.stock.dashboard.controller.ChatController;
import com.stock.dashboard.dao.AdminDao;
import com.stock.dashboard.dao.ChatDao;
import com.stock.dashboard.dao.ImageDao;
import com.stock.dashboard.dao.InquiryDao;
import com.stock.dashboard.dao.NoticeDao;
import com.stock.dashboard.dao.RefreshTokenDao;
import com.stock.dashboard.dao.StockDao;
import com.stock.dashboard.dao.UserDao;
import com.stock.dashboard.dao.UserSocialDao;
import com.stock.dashboard.dto.ChatMessageDto;
import com.stock.dashboard.dto.InquiryDto;
import com.stock.dashboard.dto.NoticeDto;
import com.stock.dashboard.dto.StockItemDto;
import com.stock.dashboard.dto.UserDto;
import com.stock.dashboard.exception.BusinessException;
import com.stock.dashboard.security.SecurityConfig;
import com.stock.dashboard.validation.InputValidator;

@DisplayName("리뷰 nit 회귀 테스트")
class ReviewNitRegressionTest {

    private static UserDto user(int id, String email) {
        UserDto u = new UserDto();
        u.setUserId(id);
        u.setEmail(email);
        u.setRole("USER");
        u.setEmailVerified("N");
        return u;
    }

    @Test
    @DisplayName("관리자: 없거나 탈퇴한 회원(0행)의 잠금 해제·권한 변경은 404")
    void adminActions_notFound() {
        AdminDao adminDao = mock(AdminDao.class);
        UserDao userDao = mock(UserDao.class);
        when(userDao.findById(5)).thenReturn(user(5, "u@test.com"));
        AdminService service = new AdminService(adminDao, mock(EmailService.class), userDao, mock(RefreshTokenDao.class), mock(UserTokenService.class));

        assertThatThrownBy(() -> service.unlockAccount(5))
                .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.NOT_FOUND));
        // 권한 변경은 0행이면 "그사이 바뀌었거나 탈퇴"라 409 다.
        assertThatThrownBy(() -> service.updateUserRole("admin@test.com", 5, "ADMIN"))
                .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.CONFLICT));
    }

    @Test
    @DisplayName("관리자 인증 메일 재발송: 같은 회원에게 1시간 3번을 넘으면 429")
    void resendVerify_limitedPerUser() throws Exception {
        UserDao userDao = mock(UserDao.class);
        when(userDao.findById(6)).thenReturn(user(6, "u@test.com"));
        EmailService email = mock(EmailService.class);
        AdminService service = new AdminService(mock(AdminDao.class), email, userDao, mock(RefreshTokenDao.class), mock(UserTokenService.class));

        for (int i = 0; i < 3; i++) service.resendVerifyEmail(6);
        assertThatThrownBy(() -> service.resendVerifyEmail(6))
                .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS));
        verify(email, times(3)).sendVerificationEmail(anyString(), any());
    }

    @Test
    @DisplayName("문의 답변 메일: 같은 문의를 다시 답해도 1시간에 한 번만 보낸다")
    void inquiryAnswerMail_oncePerInquiry() throws Exception {
        InquiryDao inquiryDao = mock(InquiryDao.class);
        EmailService email = mock(EmailService.class);
        when(inquiryDao.answer(anyLong(), anyString())).thenReturn(1);
        InquiryDto q = new InquiryDto();
        q.setUserEmail("me@test.com");
        q.setTitle("문의");
        when(inquiryDao.selectWithEmail(1L)).thenReturn(q);
        InquiryService service = new InquiryService(inquiryDao, mock(UserDao.class), email, mock(ImageDao.class), mock(AttachmentService.class));

        service.answer(1L, "답변", null, null);
        service.answer(1L, "고친 답변", null, null);

        verify(email, times(1)).sendInquiryAnsweredEmail("me@test.com", "문의");
    }

    @Test
    @DisplayName("프로필 사진: 예전 사진 삭제가 실패해도 새 사진 주소를 돌려준다")
    void profileImage_oldDeleteFailureIsNotError() throws Exception {
        UserDao userDao = mock(UserDao.class);
        S3Service s3 = mock(S3Service.class);
        when(userDao.findProfileImageUrl(1L)).thenReturn("https://old");
        when(s3.upload(any(), anyString(), anyString(), anyString())).thenReturn("https://new");
        when(userDao.updateProfileImageUrl(1L, "https://new", "https://old")).thenReturn(1);
        doThrow(new RuntimeException("s3 down")).when(s3).delete("https://old");
        UserService service = new UserService(mock(InputValidator.class), mock(StockDao.class), userDao, mock(UserSocialDao.class), s3, mock(KakaoUnlinkClient.class));
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0};

        assertThat(service.updateProfileImage(1L, new MockMultipartFile("file", "a.png", "image/png", png))).isEqualTo("https://new");
        verify(userDao).updateProfileImageUrl(1L, "https://new", "https://old");
    }

    @Test
    @DisplayName("프로필 사진: 그사이 다른 요청이 사진을 바꿨으면 방금 올린 파일을 지우고 409")
    void profileImage_concurrentChangeDeletesUpload() throws Exception {
        UserDao userDao = mock(UserDao.class);
        S3Service s3 = mock(S3Service.class);
        when(userDao.findProfileImageUrl(1L)).thenReturn("https://old");
        when(s3.upload(any(), anyString(), anyString(), anyString())).thenReturn("https://new");
        UserService service = new UserService(mock(InputValidator.class), mock(StockDao.class), userDao, mock(UserSocialDao.class), s3, mock(KakaoUnlinkClient.class));
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0};

        assertThatThrownBy(() -> service.updateProfileImage(1L, new MockMultipartFile("file", "a.png", "image/png", png)))
                .isInstanceOf(BusinessException.class).hasMessageContaining("다시 시도");
        verify(s3).delete("https://new");
        verify(s3, never()).delete("https://old");
    }

    @Test
    @DisplayName("닉네임: 내 닉네임의 대소문자만 바꾸면 중복으로 보지 않는다")
    void nickname_caseOnlyChangeIsNotDuplicate() {
        UserDao userDao = mock(UserDao.class);
        UserDto me = new UserDto();
        me.setUserId(1);
        me.setNickname("ant");
        when(userDao.findByEmail("me@test.com")).thenReturn(me);
        when(userDao.checkNicknameExists("ANT")).thenReturn(1);
        UserService service = new UserService(mock(InputValidator.class), mock(StockDao.class), userDao, mock(UserSocialDao.class), mock(S3Service.class), mock(KakaoUnlinkClient.class));

        service.updateNickname("me@test.com", "ANT");

        verify(userDao).updateNickname(me);
        assertThat(me.getNickname()).isEqualTo("ANT");
    }

    @Test
    @DisplayName("파기: 그사이 복구된 회원(0행)은 사진을 지우지 않고, 지운 회원의 사진·카카오 연결 끊기는 커밋 뒤에만 한다")
    void purge_deletesImageOnlyAfterCommit() {
        UserDao userDao = mock(UserDao.class);
        S3Service s3 = mock(S3Service.class);
        when(userDao.findProfileImageUrl(1)).thenReturn("https://img1");
        when(userDao.findProfileImageUrl(2)).thenReturn("https://img2");
        when(userDao.hardDeleteUser(1)).thenReturn(0);
        when(userDao.hardDeleteUser(2)).thenReturn(1);
        UserSocialDao socialDao = mock(UserSocialDao.class);
        KakaoUnlinkClient kakao = mock(KakaoUnlinkClient.class);
        com.stock.dashboard.dto.UserSocialDto kakaoLink = new com.stock.dashboard.dto.UserSocialDto();
        kakaoLink.setProvider("KAKAO");
        kakaoLink.setProviderUserId("4002");
        when(socialDao.selectByUserId(2)).thenReturn(java.util.List.of(kakaoLink));
        AccountPurgeService service = new AccountPurgeService(s3, userDao, mock(ImageDao.class), mock(AttachmentService.class), socialDao, kakao);

        TransactionSynchronizationManager.initSynchronization();
        try {
            service.purge(user(1, "a@test.com"));
            assertThat(TransactionSynchronizationManager.getSynchronizations()).isEmpty();

            service.purge(user(2, "b@test.com"));
            verify(s3, never()).delete(anyString());
            verify(kakao, never()).unlinkIfKakao(anyString(), anyString());   // 카카오 연결 끊기도 커밋 뒤에만
            TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
            verify(s3).delete("https://img2");
            verify(kakao).unlinkIfKakao("KAKAO", "4002");
            verify(s3, never()).delete("https://img1");
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    @DisplayName("채팅: 빈 내용·200자 초과·도배는 저장하지 않고 보낸 사람에게만 이유를 보낸다. 이모지는 한 글자로 센다")
    void chat_rejectionsSendReasonToSender() {
        ChatDao chatDao = mock(ChatDao.class);
        StockDao stockDao = mock(StockDao.class);
        UserDao userDao = mock(UserDao.class);
        when(userDao.findByEmail("me@test.com")).thenReturn(user(1, "me@test.com"));
        when(stockDao.selectItemByTicker("005930")).thenReturn(new StockItemDto());
        SimpMessagingTemplate template = mock(SimpMessagingTemplate.class);
        ChatController chat = new ChatController(chatDao, stockDao, userDao, template);
        Principal me = () -> "me@test.com";

        Map<String, String> nullContent = new HashMap<>();
        nullContent.put("content", null);
        chat.sendMessage("005930", nullContent, me);
        verify(template).convertAndSendToUser("me@test.com", "/queue/errors", Map.of("message", "메시지를 입력해 주십시오."));

        chat.sendMessage("005930", Map.of("content", "a" + "😀".repeat(200)), me);
        verify(template).convertAndSendToUser("me@test.com", "/queue/errors", Map.of("message", "메시지는 200자까지 보낼 수 있습니다."));
        verify(chatDao, never()).insertMessage(any());

        chat.sendMessage("005930", Map.of("content", "😀".repeat(200)), me);
        ArgumentCaptor<ChatMessageDto> saved = ArgumentCaptor.forClass(ChatMessageDto.class);
        verify(chatDao).insertMessage(saved.capture());
        assertThat(saved.getValue().getContent()).isEqualTo("😀".repeat(200));

        for (int i = 0; i < 5; i++) chat.sendMessage("005930", Map.of("content", "hi"), me); // 10초에 5개까지
        verify(template).convertAndSendToUser("me@test.com", "/queue/errors",
                Map.of("message", "메시지를 너무 빨리 보내고 있습니다. 잠시 후 다시 보내 주십시오."));

        // 도배 한도가 남은 새 컨트롤러로 없는 종목을 확인한다.
        new ChatController(chatDao, stockDao, userDao, template).sendMessage("000000", Map.of("content", "hi"), me);
        verify(template).convertAndSendToUser("me@test.com", "/queue/errors", Map.of("message", "없는 종목입니다."));

        assertThat(chat.handleSendError(new RuntimeException("db down")))
                .containsEntry("message", "메시지를 보내지 못했습니다. 잠시 후 다시 시도해 주십시오.");
    }

    @Test
    @DisplayName("공지 수정: pinned 를 보내지 않으면 null 로 넘겨 지금 값을 유지한다")
    void noticeUpdate_nullPinnedKeepsValue() {
        NoticeDao dao = mock(NoticeDao.class);
        when(dao.updateNotice(any())).thenReturn(1);
        NoticeService service = new NoticeService(dao, mock(UserDao.class), mock(ImageDao.class), mock(AttachmentService.class));

        service.update(1L, "제목", "내용", null, null, null);
        service.update(1L, "제목", "내용", true, null, null);

        ArgumentCaptor<NoticeDto> dto = ArgumentCaptor.forClass(NoticeDto.class);
        verify(dao, times(2)).updateNotice(dto.capture());
        assertThat(dto.getAllValues()).extracting(NoticeDto::getPinned).containsExactly(null, "Y");
    }

    @Test
    @DisplayName("CORS: localhost 는 설정한 서버에서만 허용한다(기본값엔 없음)")
    void cors_localhostOnlyWhenConfigured() {
        assertThat(SecurityConfig.allowedOrigins(List.of())).noneMatch(o -> o.contains("localhost")).contains("https://jyyouk.shop");
        assertThat(SecurityConfig.allowedOrigins(List.of(" http://localhost:5173 ", ""))).contains("http://localhost:5173").doesNotContain("");
    }
}
