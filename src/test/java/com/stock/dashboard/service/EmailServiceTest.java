package com.stock.dashboard.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.Flow;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.stock.dashboard.exception.BusinessException;

@DisplayName("EmailService: 공통 틀로 html·text 를 함께 보낸다")
class EmailServiceTest {

    private static final String BASE = "https://jyyouk.store";

    private final HttpClient httpClient = mock(HttpClient.class);
    private final EmailService service = new EmailService(httpClient);
    @SuppressWarnings("unchecked")
    private final HttpResponse<String> response = mock(HttpResponse.class);

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() throws Exception {
        ReflectionTestUtils.setField(service, "apiKey", "test");
        ReflectionTestUtils.setField(service, "fromEmail", "개미레이더 <no-reply@jyyouk.store>");
        ReflectionTestUtils.setField(service, "baseUrl", BASE);
        when(response.statusCode()).thenReturn(200);
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(response);
    }

    /** 실제로 Resend 에 보낸 JSON 본문 */
    @SuppressWarnings("unchecked")
    private JsonNode sent() throws Exception {
        ArgumentCaptor<HttpRequest> req = ArgumentCaptor.forClass(HttpRequest.class);
        verify(httpClient).send(req.capture(), any(HttpResponse.BodyHandler.class));
        HttpResponse.BodySubscriber<String> body = HttpResponse.BodySubscribers.ofString(StandardCharsets.UTF_8);
        req.getValue().bodyPublisher().orElseThrow().subscribe(new Flow.Subscriber<ByteBuffer>() {
            @Override public void onSubscribe(Flow.Subscription s) { body.onSubscribe(s); }
            @Override public void onNext(ByteBuffer item) { body.onNext(List.of(item)); }
            @Override public void onError(Throwable t) { body.onError(t); }
            @Override public void onComplete() { body.onComplete(); }
        });
        return new ObjectMapper().readTree(body.getBody().toCompletableFuture().join());
    }

    private static void assertCommonFields(JsonNode json, String link) {
        assertThat(json.path("from").asText()).isEqualTo("개미레이더 <no-reply@jyyouk.store>");
        assertThat(json.path("to").get(0).asText()).isEqualTo("me@test.com");
        assertThat(json.path("subject").asText()).startsWith("[개미레이더] ");
        String html = json.path("html").asText();
        String text = json.path("text").asText();
        assertThat(html).contains(BASE + "/icons/icon-192.png", "발신 전용", BASE + "/profile?section=inquiry");
        assertThat(text).contains("발신 전용").isNotBlank().doesNotContain("<p", "<div", "<table", "<b>", "&lt;");
        if (link != null) {
            assertThat(html).contains(link, "버튼이 눌리지 않으면");
            assertThat(text).contains(link);
        }
    }

    @Test
    @DisplayName("인증 메일: 받는 주소가 보이고, 인증 링크가 html·text 에 모두 있다")
    void verification() throws Exception {
        service.sendVerificationEmail("me@test.com", "tok123");
        JsonNode json = sent();
        assertCommonFields(json, BASE + "/verify-email?token=tok123");
        assertThat(json.path("subject").asText()).isEqualTo("[개미레이더] 이메일 인증을 완료해 주십시오");
        assertThat(json.path("html").asText()).contains("me@test.com", "24시간");
    }

    @Test
    @DisplayName("비밀번호 재설정 메일: 재설정 링크가 html·text 에 모두 있다")
    void passwordReset() throws Exception {
        service.sendPasswordResetEmail("me@test.com", "tok456");
        assertCommonFields(sent(), BASE + "/reset-password?token=tok456");
    }

    @Test
    @DisplayName("임시 비밀번호 메일: 비밀번호와 변경 안내, 로그인 링크")
    void tempPassword() throws Exception {
        service.sendTempPasswordEmail("me@test.com", "Ab1!<x>");
        JsonNode json = sent();
        assertCommonFields(json, BASE + "/login");
        assertThat(json.path("html").asText()).contains("Ab1!&lt;x&gt;", "#D93025", "로그인한 뒤 바로 비밀번호를 바꿔 주십시오.");
        assertThat(json.path("text").asText()).contains("Ab1!<x>");
    }

    @Test
    @DisplayName("문의 답변 메일: 제목의 <script> 는 html 에 이스케이프되어 들어간다")
    void inquiryAnswered() throws Exception {
        service.sendInquiryAnsweredEmail("me@test.com", "<script>alert(1)</script>");
        JsonNode json = sent();
        assertCommonFields(json, BASE + "/profile?section=inquiry");
        assertThat(json.path("html").asText()).contains("&lt;script&gt;alert(1)&lt;/script&gt;").doesNotContain("<script>");
        assertThat(json.path("html").asText()).contains("답변 확인하기");
    }

    @Test
    @DisplayName("수집 완료 메일(관리자): 버튼 없이 기간·종목 수만")
    void bulkCollectComplete() throws Exception {
        service.sendBulkCollectCompleteEmail("me@test.com", 2700, "20160101", "20261204");
        JsonNode json = sent();
        assertCommonFields(json, null);
        assertThat(json.path("html").asText()).doesNotContain("버튼이 눌리지 않으면");
        assertThat(json.path("text").asText()).contains("20160101 ~ 20261204", "2700 종목");
    }

    @Test
    @SuppressWarnings("unchecked")
    @DisplayName("Resend 연결 실패·시간 초과는 500 이 아니라 502 와 안내 문구")
    void resendConnectionFailure_is502() throws Exception {
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenThrow(new java.net.http.HttpTimeoutException("timeout"));
        assertThatThrownBy(() -> service.sendVerificationEmail("me@test.com", "t"))
                .hasMessage("메일을 보내지 못했습니다. 잠시 후 다시 시도해 주십시오.")
                .extracting(e -> ((BusinessException) e).getStatus()).isEqualTo(org.springframework.http.HttpStatus.BAD_GATEWAY);
    }

    @Test
    @DisplayName("Resend 가 4xx 를 돌려주면 발송 실패(BusinessException)")
    void resendError() {
        when(response.statusCode()).thenReturn(403);
        assertThatThrownBy(() -> service.sendVerificationEmail("me@test.com", "t"))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("글자 버전: 줄·칸을 살려 태그를 걷고, '<'·공백이 아주 많아도 금방 끝난다(정규식 없음)")
    void toText() {
        assertThat(EmailService.toText("<p>안녕 &lt;b&gt;</p><table><tr><td>기간</td><td><b>1 ~ 2</b></td></tr></table>"))
                .isEqualTo("안녕 <b>\n기간 1 ~ 2");
        String hostile = "<".repeat(200_000) + " ".repeat(200_000) + "\n";
        org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(2),
                () -> EmailService.toText(hostile));
    }
}
