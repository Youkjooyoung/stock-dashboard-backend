package com.stock.dashboard.scheduler;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.stock.dashboard.dto.UserDto;
import com.stock.dashboard.service.AccountPurgeService;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/** 매일 새벽 4시에 복구 기간이 지난 탈퇴 회원의 개인정보를 파기하고, 7일 지난 미인증 가입 계정을 지운다. 한 명이 실패해도 나머지는 계속한다. */
@Slf4j
@Component
@RequiredArgsConstructor
public class AccountPurgeScheduler {

    private final AccountPurgeService purgeService;

    @Scheduled(cron = "0 0 4 * * *", zone = "Asia/Seoul")
    public void purgeExpiredAccounts() {
        for (UserDto user : purgeService.findExpired()) {
            try {
                purgeService.purge(user);
            } catch (Exception e) {
                log.error("[파기] 실패 userId={}: {}", user.getUserId(), e.getMessage(), e);
            }
        }
        try {
            purgeService.purgeUnverified();
        } catch (Exception e) {
            log.error("[파기] 미인증 가입 계정 삭제 실패: {}", e.getMessage(), e);
        }
    }
}
