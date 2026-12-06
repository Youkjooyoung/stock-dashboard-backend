package com.stock.dashboard.service;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.stock.dashboard.exception.BusinessException;

@DisplayName("[보안] AI 사용량 제한")
class AiUsageLimiterTest {

    /** 테스트에서 시간을 직접 움직이기 위한 시계 */
    static class MovableClock extends Clock {
        private Instant now = Instant.parse("2026-10-15T00:00:00Z");
        void advance(Duration d) { now = now.plus(d); }
        @Override public Instant instant() { return now; }
        @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
    }

    @Test
    @DisplayName("1시간에 정한 횟수를 넘으면 429 업무 오류")
    void blocksAfterLimit() {
        AiUsageLimiter limiter = new AiUsageLimiter(2, new MovableClock());
        limiter.acquire("me@test.com");
        limiter.acquire("me@test.com");

        assertThatThrownBy(() -> limiter.acquire("me@test.com"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("1시간에 2회");
    }

    @Test
    @DisplayName("사용자마다 따로 센다")
    void countsPerUser() {
        AiUsageLimiter limiter = new AiUsageLimiter(1, new MovableClock());
        limiter.acquire("a@test.com");

        assertThatCode(() -> limiter.acquire("b@test.com")).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("1시간이 지나면 다시 사용할 수 있다")
    void resetsAfterWindow() {
        MovableClock clock = new MovableClock();
        AiUsageLimiter limiter = new AiUsageLimiter(1, clock);
        limiter.acquire("me@test.com");

        clock.advance(Duration.ofMinutes(61));

        assertThatCode(() -> limiter.acquire("me@test.com")).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("과금되지 않은 실패(503: 키 없음·API 오류 응답)는 횟수를 돌려주고, 그 밖의 실패(502: 시간 초과 등)는 돌려주지 않는다")
    void analyzeReleasesOnlyUnbilledFailures() {
        AiUsageLimiter limiter = new AiUsageLimiter(1, new MovableClock());
        AiAnalysisService ai = org.mockito.Mockito.mock(AiAnalysisService.class);
        var controller = new com.stock.dashboard.controller.AiAnalysisController(ai, limiter,
                org.mockito.Mockito.mock(UserService.class));
        var body = java.util.Map.of("prompt", "삼성전자 분석");

        org.mockito.Mockito.when(ai.analyze(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any()))
                .thenThrow(new BusinessException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "x"));
        assertThatThrownBy(() -> controller.analyze("me@test.com", body)).isInstanceOf(BusinessException.class);
        org.assertj.core.api.Assertions.assertThat(limiter.usage("me@test.com").used()).isZero();

        org.mockito.Mockito.reset(ai);
        org.mockito.Mockito.when(ai.analyze(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any()))
                .thenThrow(new BusinessException(org.springframework.http.HttpStatus.BAD_GATEWAY, "x"));
        assertThatThrownBy(() -> controller.analyze("me@test.com", body)).isInstanceOf(BusinessException.class);
        org.assertj.core.api.Assertions.assertThat(limiter.usage("me@test.com").used()).isEqualTo(1);
    }
}
