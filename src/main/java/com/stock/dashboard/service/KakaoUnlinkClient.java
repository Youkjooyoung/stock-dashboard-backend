package com.stock.dashboard.service;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import com.stock.dashboard.config.HttpClientConfig;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 카카오 연결 끊기(어드민 키). 카카오 연동 해제·탈퇴 파기 때 부른다.
 * 부르지 않으면 사용자의 카카오계정 "연결된 서비스"에 개미레이더가 계속 남는다(카카오 정책상 필수).
 * 실패해도 예외를 던지지 않는다: 우리 쪽 해제·파기가 카카오 장애 때문에 막히면 안 된다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class KakaoUnlinkClient {

    static final String UNLINK_URL = "https://kapi.kakao.com/v1/user/unlink";

    private final HttpClient httpClient;

    @Value("${kakao.admin-key:}") private String adminKey;

    /** provider 가 KAKAO 이고 회원번호가 있을 때만 연결을 끊는다. 끊었으면 true. */
    public boolean unlinkIfKakao(String provider, String providerUserId) {
        if (!"KAKAO".equalsIgnoreCase(provider) || !StringUtils.hasText(providerUserId)) return false;
        if (!StringUtils.hasText(adminKey)) {
            log.warn("[카카오 연결 끊기] KAKAO_ADMIN_KEY 가 없어 건너뜀");
            return false;
        }
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(UNLINK_URL))
                .timeout(HttpClientConfig.REQUEST_TIMEOUT)
                .header("Authorization", "KakaoAK " + adminKey)
                .header("Content-Type", "application/x-www-form-urlencoded;charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(
                        "target_id_type=user_id&target_id=" + URLEncoder.encode(providerUserId, StandardCharsets.UTF_8)))
                .build();
        try {
            int status = httpClient.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
            if (status / 100 == 2) return true;
            log.warn("[카카오 연결 끊기] 실패 status={}", status);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("[카카오 연결 끊기] 중단됨");
        } catch (Exception e) {
            log.warn("[카카오 연결 끊기] 호출 실패: {}", e.getClass().getSimpleName());
        }
        return false;
    }
}
