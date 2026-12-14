package com.stock.dashboard.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import com.stock.dashboard.service.PriceAlertService;
import com.stock.dashboard.service.SignalService;
import com.stock.dashboard.service.StockService;

@DisplayName("시세 백필: 오늘(아직 데이터 없음)은 빼고 지난 5영업일을 채운다")
class StockSchedulerTest {

    @Test
    void backfill_fiveBusinessDaysBeforeToday() throws Exception {
        StockService stockService = mock(StockService.class);
        SimpMessagingTemplate messaging = mock(SimpMessagingTemplate.class);
        SignalService signalService = mock(SignalService.class);
        StockScheduler scheduler = new StockScheduler(mock(PriceAlertService.class), stockService, signalService, messaging);

        scheduler.collectMissingOnStartup();

        ArgumentCaptor<String> days = ArgumentCaptor.forClass(String.class);
        verify(stockService, times(5)).saveStockPrices(days.capture());
        String today = LocalDate.now(ZoneId.of("Asia/Seoul")).format(DateTimeFormatter.BASIC_ISO_DATE);
        assertThat(days.getAllValues()).doesNotContain(today).doesNotHaveDuplicates();
        // 갱신 알림은 백필이 끝난 뒤 한 번만(날짜마다 보내면 접속자 전원이 5번씩 다시 읽었다)
        verify(signalService, times(1)).getSignals(); // 첫 방문자가 계산을 기다리지 않게 미리 채운다
        verify(messaging, times(1)).convertAndSend(org.mockito.ArgumentMatchers.eq("/topic/prices"), org.mockito.ArgumentMatchers.any(Object.class));
    }
}
