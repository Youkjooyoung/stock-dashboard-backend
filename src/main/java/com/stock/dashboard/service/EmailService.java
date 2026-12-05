package com.stock.dashboard.service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.util.HtmlUtils;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.stock.dashboard.config.HttpClientConfig;
import com.stock.dashboard.exception.BusinessException;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/** Resend API 로 메일을 보낸다(가입 인증, 비밀번호 재설정, 임시 비밀번호, 수집 완료 알림, 문의 답변 알림). */
@Slf4j
@Service
@RequiredArgsConstructor
public class EmailService {

    private static final String RESEND_URL = "https://api.resend.com/emails";

    @Value("${resend.api.key}")
    private String apiKey;

    @Value("${resend.from.email}")
    private String fromEmail;

    @Value("${app.base.url}")
    private String baseUrl;

    private final HttpClient   httpClient;
    private final ObjectMapper mapper = new ObjectMapper();

    public void sendVerificationEmail(String toEmail, String token) throws Exception {
        String verifyUrl = baseUrl + "/verify-email?token=" + token;
        String html = """
            <div style="font-family:sans-serif;max-width:480px;margin:0 auto">
              <h2 style="color:#00ff88">개미레이더 이메일 인증</h2>
              <p>아래 버튼을 클릭하여 이메일 인증을 완료해 주세요.</p>
              <a href="%s"
                 style="display:inline-block;padding:12px 24px;background:#00ff88;
                        color:#000;border-radius:8px;text-decoration:none;font-weight:bold">
                이메일 인증하기
              </a>
              <p style="color:#999;font-size:12px;margin-top:16px">본 링크는 24시간 동안 유효합니다.</p>
            </div>
            """.formatted(verifyUrl);
        int status = callResend(buildPayload(toEmail, "[개미레이더] 이메일 인증을 완료해 주세요", html));
        log.info("[이메일] 인증 메일 발송: {} ({})", maskEmail(toEmail), status);
    }

    public void sendPasswordResetEmail(String toEmail, String token) throws Exception {
        String resetUrl = baseUrl + "/reset-password?token=" + token;
        String html = """
            <div style="font-family:sans-serif;max-width:480px;margin:0 auto">
              <h2 style="color:#03C75A">개미레이더 비밀번호 재설정</h2>
              <p>아래 버튼을 클릭하여 비밀번호를 재설정해 주세요.</p>
              <a href="%s"
                 style="display:inline-block;padding:12px 24px;background:#03C75A;
                        color:#fff;border-radius:8px;text-decoration:none;font-weight:bold">
                비밀번호 재설정하기
              </a>
              <p style="color:#999;font-size:12px;margin-top:16px">
                본 링크는 1시간 동안 유효합니다. 본인이 요청하지 않은 경우 무시하세요.
              </p>
            </div>
            """.formatted(resetUrl);
        int status = callResend(buildPayload(toEmail, "[개미레이더] 비밀번호 재설정 안내", html));
        log.info("[이메일] 비밀번호 재설정 메일 발송: {} ({})", maskEmail(toEmail), status);
    }

    public void sendBulkCollectCompleteEmail(String toEmail, int total, String startDate, String endDate) throws Exception {
        String html = """
            <div style="font-family:sans-serif;max-width:480px;margin:0 auto">
              <h2 style="color:#00ff88">✅ 주식 과거 데이터 수집 완료</h2>
              <p>전체 종목 과거 데이터 수집이 완료되었습니다.</p>
              <table style="border-collapse:collapse;width:100%%">
                <tr><td style="padding:8px;color:#999">수집 기간</td><td style="padding:8px"><b>%s ~ %s</b></td></tr>
                <tr><td style="padding:8px;color:#999">수집 종목</td><td style="padding:8px"><b>%d 종목</b></td></tr>
              </table>
            </div>
            """.formatted(startDate, endDate, total);
        int status = callResend(buildPayload(toEmail, "[개미레이더] 과거 데이터 수집 완료", html));
        log.info("[이메일] 수집 완료 알림 발송: {} ({})", maskEmail(toEmail), status);
    }

    /** 문의 작성자에게 답변이 달렸음을 알린다. 답변 내용은 메일에 넣지 않고 사이트에서 보게 한다. */
    public void sendInquiryAnsweredEmail(String toEmail, String inquiryTitle) throws Exception {
        String html = """
            <div style="font-family:sans-serif;max-width:480px;margin:0 auto">
              <h2 style="color:#00ff88">개미레이더 1:1 문의 답변</h2>
              <p>남기신 문의에 답변이 등록되었습니다.</p>
              <p style="background:#f5f7fa;border-radius:8px;padding:12px 16px">%s</p>
              <a href="%s"
                 style="display:inline-block;padding:12px 24px;background:#00ff88;
                        color:#000;text-decoration:none;border-radius:6px;font-weight:bold">
                답변 확인하기
              </a>
            </div>
            """.formatted(HtmlUtils.htmlEscape(inquiryTitle == null ? "" : inquiryTitle), baseUrl + "/profile?section=inquiry");
        int status = callResend(buildPayload(toEmail, "[개미레이더] 문의에 답변이 등록되었습니다", html));
        log.info("[이메일] 문의 답변 알림 발송: {} ({})", maskEmail(toEmail), status);
    }

    /**
     * 소셜 로그인에서 인증된 이메일을 못 받아 만든 주소(kakao_123@kakao.com, google_456@google.com). 메일을 보낼 수 없다.
     * 형식 전체를 본다. 앞부분만 보면 kakao_fan@gmail.com 같은 실제 주소에도 메일을 보내지 않았다.
     */
    public static boolean isAutoGeneratedEmail(String email) {
        return email != null && email.matches("(kakao_\\d*@kakao|google_\\d*@google)\\.com");
    }

    public void sendTempPasswordEmail(String toEmail, String tempPassword) throws Exception {
        String html = """
            <div style="font-family:sans-serif;max-width:480px;margin:0 auto">
              <h2 style="color:#4f8ef7">개미레이더 계정 복구</h2>
              <p>탈퇴된 계정이 복구되었습니다. 아래 임시 비밀번호로 로그인해주세요.</p>
              <div style="background:#f5f7fa;border-radius:8px;padding:16px 20px;margin:16px 0;text-align:center">
                <p style="margin:0 0 4px;color:#999;font-size:12px">임시 비밀번호</p>
                <p style="margin:0;font-size:20px;font-weight:bold;letter-spacing:2px;color:#333">%s</p>
              </div>
              <p style="color:#e24c4b;font-size:13px;font-weight:bold">로그인 후 반드시 비밀번호를 변경해주세요.</p>
              <p style="color:#999;font-size:12px;margin-top:16px">본인이 요청하지 않은 경우 이 이메일을 무시하세요.</p>
            </div>
            """.formatted(tempPassword);
        int status = callResend(buildPayload(toEmail, "[개미레이더] 계정 복구 - 임시 비밀번호 안내", html));
        log.info("[이메일] 임시 비밀번호 발송: {} ({})", maskEmail(toEmail), status);
    }

    private String buildPayload(String toEmail, String subject, String html) throws Exception {
        return mapper.writeValueAsString(Map.of(
            "from",    fromEmail,
            "to",      new String[]{ toEmail },
            "subject", subject,
            "html",    html
        ));
    }

    // 발송 실패(4xx/5xx)를 성공으로 처리하지 않도록 상태 코드를 확인한다.
    private int callResend(String json) throws Exception {
        HttpResponse<String> response = httpClient.send(
            HttpRequest.newBuilder()
                .uri(URI.create(RESEND_URL))
                .timeout(HttpClientConfig.REQUEST_TIMEOUT)
                .header("Authorization", "Bearer " + apiKey)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        int status = response.statusCode();
        if (status < 200 || status >= 300) {
            log.error("[이메일] Resend 발송 실패: status={}", status);
            throw new BusinessException(HttpStatus.BAD_GATEWAY, "메일 발송에 실패했습니다. 잠시 후 다시 시도해주세요.");
        }
        return status;
    }

    // 로그에 받는 사람 이메일(개인정보)을 그대로 남기지 않는다. 예) hong@test.com → ho***@test.com
    static String maskEmail(String email) {
        if (email == null) return "";
        int at = email.indexOf('@');
        if (at < 1) return "***";
        return email.substring(0, Math.min(2, at)) + "***" + email.substring(at);
    }
}
