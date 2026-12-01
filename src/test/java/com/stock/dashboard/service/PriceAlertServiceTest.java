package com.stock.dashboard.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("급등락 알림: 직전 평일 시세일 때만 보낸다")
class PriceAlertServiceTest {

    @Test
    @DisplayName("평일 다음 날이면 보낸다(화요일 → 월요일 시세)")
    void weekday() {
        assertThat(PriceAlertService.isPreviousWeekday("20261130", LocalDate.of(2026, 12, 1))).isTrue();
    }

    @Test
    @DisplayName("월요일이면 금요일 시세를 보낸다")
    void monday() {
        assertThat(PriceAlertService.isPreviousWeekday("20261127", LocalDate.of(2026, 11, 30))).isTrue();
    }

    @Test
    @DisplayName("수요일 휴장 다음 목요일에는 최신이 화요일이라 보내지 않는다(어제 이미 보냄)")
    void dayAfterHoliday() {
        assertThat(PriceAlertService.isPreviousWeekday("20261201", LocalDate.of(2026, 12, 3))).isFalse();
    }
}
