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
import com.stock.dashboard.service.StockService;

@DisplayName("시세 백필: 오늘(아직 데이터 없음)은 빼고 지난 5영업일을 채운다")
class StockSchedulerTest {

    @Test
    void backfill_fiveBusinessDaysBeforeToday() throws Exception {
        StockService stockService = mock(StockService.class);
        StockScheduler scheduler = new StockScheduler(mock(PriceAlertService.class), stockService, mock(SimpMessagingTemplate.class));

        scheduler.collectMissingOnStartup();

        ArgumentCaptor<String> days = ArgumentCaptor.forClass(String.class);
        verify(stockService, times(5)).saveStockPrices(days.capture());
        String today = LocalDate.now(ZoneId.of("Asia/Seoul")).format(DateTimeFormatter.BASIC_ISO_DATE);
        assertThat(days.getAllValues()).doesNotContain(today).doesNotHaveDuplicates();
    }
}
