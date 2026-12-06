package com.stock.dashboard.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class RequestLimiterTest {

    @Test
    @DisplayName("retryAfter: 한도에 걸리면 가장 오래된 기록이 빠질 때까지 남은 시간, 한도 미만이면 0")
    void retryAfter() {
        AiUsageLimiterTest.MovableClock clock = new AiUsageLimiterTest.MovableClock();
        RequestLimiter limiter = new RequestLimiter(2, Duration.ofMinutes(15), clock);

        limiter.tryAcquire("k");
        assertThat(limiter.retryAfter("k")).isZero();
        clock.advance(Duration.ofMinutes(5));
        limiter.tryAcquire("k");
        clock.advance(Duration.ofMinutes(1));
        assertThat(limiter.retryAfter("k")).isEqualTo(Duration.ofMinutes(9));

        clock.advance(Duration.ofMinutes(9));
        assertThat(limiter.retryAfter("k")).isZero();
        assertThat(limiter.retryAfter("none")).isZero();
    }
}
