package com.stock.dashboard.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 키(사용자·이메일 등)별로 최근 window 동안 max 번까지만 허용하는 제한기.
 * 서버 한 대(메모리) 기준이다. 키는 실제 회원처럼 개수가 정해진 값만 넣는다(아무 문자열이나 넣으면 메모리가 늘어난다).
 */
public class RequestLimiter {

    private final int      max;
    private final Duration window;
    private final Clock    clock;
    private final Map<String, Deque<Instant>> usage = new ConcurrentHashMap<>();

    public RequestLimiter(int max, Duration window, Clock clock) {
        this.max = max;
        this.window = window;
        this.clock = clock;
    }

    public int max() {
        return max;
    }

    /** 최근 window 동안 기록된 횟수. 비었으면 키를 지워 메모리가 계속 늘지 않게 한다. */
    public int count(String key) {
        Deque<Instant> calls = usage.get(key);
        if (calls == null) return 0;
        Instant windowStart = clock.instant().minus(window);
        synchronized (calls) {
            while (!calls.isEmpty() && !calls.peekFirst().isAfter(windowStart)) {
                calls.pollFirst();
            }
            if (calls.isEmpty()) usage.remove(key, calls);
            return calls.size();
        }
    }

    /** 한도에 걸린 키가 다시 허용되기까지 남은 시간. 한도 미만이면 0. */
    public Duration retryAfter(String key) {
        Deque<Instant> calls = usage.get(key);
        if (calls == null) return Duration.ZERO;
        Instant now = clock.instant();
        Instant windowStart = now.minus(window);
        synchronized (calls) {
            while (!calls.isEmpty() && !calls.peekFirst().isAfter(windowStart)) {
                calls.pollFirst();
            }
            if (calls.size() < max) return Duration.ZERO;
            return Duration.between(now, calls.peekFirst().plus(window));
        }
    }

    /** 허용되면 기록하고 true, 한도를 넘었으면 false. */
    public boolean tryAcquire(String key) {
        Instant now = clock.instant();
        Instant windowStart = now.minus(window);
        Deque<Instant> calls = usage.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (calls) {
            while (!calls.isEmpty() && !calls.peekFirst().isAfter(windowStart)) {
                calls.pollFirst();
            }
            if (calls.size() >= max) return false;
            calls.addLast(now);
            return true;
        }
    }

    /** 방금 tryAcquire 로 남긴 기록 하나를 되돌린다(예: 로그인 성공은 실패 횟수에 넣지 않는다). */
    public void release(String key) {
        Deque<Instant> calls = usage.get(key);
        if (calls == null) return;
        synchronized (calls) {
            calls.pollLast();
        }
    }
}
