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

    @Test
    @DisplayName("만료된 키는 주기적으로 지워져 한 번씩만 온 키(IP·이메일)가 쌓이지 않는다")
    void sweepsExpiredKeys() {
        AiUsageLimiterTest.MovableClock clock = new AiUsageLimiterTest.MovableClock();
        RequestLimiter limiter = new RequestLimiter(5, Duration.ofMinutes(1), clock);

        for (int i = 0; i < RequestLimiter.SWEEP_EVERY - 1; i++) limiter.tryAcquire("ip-" + i);
        assertThat(limiter.keyCount()).isEqualTo(RequestLimiter.SWEEP_EVERY - 1);

        clock.advance(Duration.ofMinutes(2));
        limiter.tryAcquire("new");
        assertThat(limiter.keyCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("release 로 마지막 기록을 되돌리면 다시 허용되고, 비면 키가 지워진다")
    void releaseFreesSlot() {
        RequestLimiter limiter = new RequestLimiter(1, Duration.ofHours(1), new AiUsageLimiterTest.MovableClock());
        assertThat(limiter.tryAcquire("u")).isTrue();
        assertThat(limiter.tryAcquire("u")).isFalse();
        limiter.release("u");
        assertThat(limiter.keyCount()).isZero();
        assertThat(limiter.tryAcquire("u")).isTrue();
    }
}
