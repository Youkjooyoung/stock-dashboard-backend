package com.stock.dashboard.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 키(사용자·이메일 등)별로 최근 window 동안 max 번까지만 허용하는 제한기. 서버 한 대(메모리) 기준이다.
 * 기록이 모두 만료된 키는 지운다. 키마다 ConcurrentHashMap.compute 로 처리해, 지우는 중인 키에 기록이 끼어들지 않는다.
 */
public class RequestLimiter {

    // 이 횟수마다 tryAcquire 가 전체 키를 훑어 만료된 키를 지운다(IP·이메일처럼 끝없이 바뀌는 키 대비).
    static final int SWEEP_EVERY = 1_000;

    private final int      max;
    private final Duration window;
    private final Clock    clock;
    private final ConcurrentHashMap<String, Deque<Instant>> usage = new ConcurrentHashMap<>();
    private final AtomicInteger calls = new AtomicInteger();

    public RequestLimiter(int max, Duration window, Clock clock) {
        this.max = max;
        this.window = window;
        this.clock = clock;
    }

    public int max() {
        return max;
    }

    /** 최근 window 동안 기록된 횟수. */
    public int count(String key) {
        int[] size = {0};
        usage.computeIfPresent(key, (k, q) -> {
            prune(q, clock.instant());
            size[0] = q.size();
            return q.isEmpty() ? null : q;
        });
        return size[0];
    }

    /** 한도에 걸린 키가 다시 허용되기까지 남은 시간. 한도 미만이면 0. */
    public Duration retryAfter(String key) {
        Instant now = clock.instant();
        Duration[] left = {Duration.ZERO};
        usage.computeIfPresent(key, (k, q) -> {
            prune(q, now);
            if (q.size() >= max) left[0] = Duration.between(now, q.peekFirst().plus(window));
            return q.isEmpty() ? null : q;
        });
        return left[0];
    }

    /** 허용되면 기록하고 true, 한도를 넘었으면 false. */
    public boolean tryAcquire(String key) {
        Instant now = clock.instant();
        if (calls.incrementAndGet() % SWEEP_EVERY == 0) sweep(now);
        boolean[] ok = {false};
        usage.compute(key, (k, q) -> {
            if (q == null) q = new ArrayDeque<>();
            prune(q, now);
            if (q.size() < max) {
                q.addLast(now);
                ok[0] = true;
            }
            return q.isEmpty() ? null : q;
        });
        return ok[0];
    }

    /** 방금 tryAcquire 로 남긴 기록 하나를 되돌린다(예: 로그인 성공·메일 발송 실패는 횟수에 넣지 않는다). */
    public void release(String key) {
        usage.computeIfPresent(key, (k, q) -> {
            q.pollLast();
            return q.isEmpty() ? null : q;
        });
    }

    int keyCount() {
        return usage.size();
    }

    private void sweep(Instant now) {
        for (String key : usage.keySet()) {
            usage.computeIfPresent(key, (k, q) -> {
                prune(q, now);
                return q.isEmpty() ? null : q;
            });
        }
    }

    private void prune(Deque<Instant> q, Instant now) {
        Instant windowStart = now.minus(window);
        while (!q.isEmpty() && !q.peekFirst().isAfter(windowStart)) q.pollFirst();
    }
}
