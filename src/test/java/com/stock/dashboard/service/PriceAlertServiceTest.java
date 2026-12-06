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

    private static com.stock.dashboard.dto.StockPriceDto price(String ticker, String basDt, long open, long close) {
        com.stock.dashboard.dto.StockPriceDto p = new com.stock.dashboard.dto.StockPriceDto();
        p.setSrtnCd(ticker);
        p.setItmsNm(ticker);
        p.setBasDt(basDt);
        p.setMkp(open);
        p.setClpr(close);
        return p;
    }

    @Test
    @DisplayName("시가 대비 ±10% 이상인 종목만, 그 종목을 관심 등록한 회원에게 개인 큐로 보낸다(시가 0 은 건너뜀)")
    void checkBigMoveStocks_sendsOnlyBigMoves() {
        com.stock.dashboard.dao.StockDao stockDao = org.mockito.Mockito.mock(com.stock.dashboard.dao.StockDao.class);
        com.stock.dashboard.dao.UserDao userDao = org.mockito.Mockito.mock(com.stock.dashboard.dao.UserDao.class);
        org.springframework.messaging.simp.SimpMessagingTemplate messaging =
                org.mockito.Mockito.mock(org.springframework.messaging.simp.SimpMessagingTemplate.class);
        PriceAlertService service = new PriceAlertService(org.mockito.Mockito.mock(com.stock.dashboard.dao.PriceAlertDao.class),
                messaging, stockDao, userDao, org.mockito.Mockito.mock(UserService.class));
        LocalDate prev = LocalDate.now(java.time.ZoneId.of("Asia/Seoul")).minusDays(1);
        while (prev.getDayOfWeek().getValue() >= 6) prev = prev.minusDays(1);
        String basDt = prev.format(java.time.format.DateTimeFormatter.BASIC_ISO_DATE);
        org.mockito.Mockito.when(stockDao.selectLatestPrices()).thenReturn(java.util.List.of(
                price("UP", basDt, 1000, 1100),     // +10% → 보냄
                price("DOWN", basDt, 1000, 899),    // -10.1% → 보냄
                price("FLAT", basDt, 1000, 1099),   // +9.9% → 안 보냄
                price("ZERO", basDt, 0, 1000)));    // 시가 0 → 건너뜀
        org.mockito.Mockito.when(userDao.selectUserEmailsByWatchTicker(org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(java.util.List.of("me@test.com"));

        service.checkBigMoveStocks();

        org.mockito.Mockito.verify(userDao).selectUserEmailsByWatchTicker("UP");
        org.mockito.Mockito.verify(userDao).selectUserEmailsByWatchTicker("DOWN");
        org.mockito.Mockito.verifyNoMoreInteractions(userDao);
        org.mockito.Mockito.verify(messaging, org.mockito.Mockito.times(2))
                .convertAndSendToUser(org.mockito.ArgumentMatchers.eq("me@test.com"), org.mockito.ArgumentMatchers.eq("/queue/alert"),
                        org.mockito.ArgumentMatchers.any(Object.class));
    }
}
