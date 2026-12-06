package com.stock.dashboard.service;

import java.time.Clock;
import java.time.Duration;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import com.stock.dashboard.dto.AiUsageDto;
import com.stock.dashboard.exception.BusinessException;

/**
 * 사용자별 AI 분석 호출 횟수 제한(최근 1시간 기준).
 * Claude API 호출은 건마다 요금이 나가므로, 로그인만 하면 무제한으로 호출되던 문제를 막는다.
 * 서버 한 대(메모리) 기준 구현이다.
 */
@Component
public class AiUsageLimiter {

    private final RequestLimiter limiter;

    @Autowired
    public AiUsageLimiter(@Value("${ai.rate-limit.per-hour:20}") int maxPerHour) {
        this(maxPerHour, Clock.systemUTC());
    }

    AiUsageLimiter(int maxPerHour, Clock clock) {
        this.limiter = new RequestLimiter(maxPerHour, Duration.ofHours(1), clock);
    }

    /** 최근 1시간 사용 횟수와 한도(계정 설정의 AI 사용 화면용) */
    public AiUsageDto usage(String userKey) {
        return new AiUsageDto(limiter.count(userKey), limiter.max(), 60);
    }

    /** 과금되지 않은 실패(키 없음, API 오류 응답)는 사용 횟수에서 뺀다. */
    public void release(String userKey) {
        limiter.release(userKey);
    }

    public void acquire(String userKey) {
        if (!limiter.tryAcquire(userKey)) {
            throw new BusinessException(HttpStatus.TOO_MANY_REQUESTS,
                    "AI 분석은 1시간에 " + limiter.max() + "회까지 사용할 수 있습니다. 잠시 후 다시 시도해주세요.");
        }
    }
}
