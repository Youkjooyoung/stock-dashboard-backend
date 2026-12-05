package com.stock.dashboard.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import com.stock.dashboard.dao.StockDao;
import com.stock.dashboard.dto.StockItemDto;
import com.stock.dashboard.dto.StockPriceDto;

/**
 * [회귀] 기간 수집·전체 종목 수집이 같은 클래스 안에서 저장 메소드를 불러 @CacheEvict 가 동작하지 않던 문제.
 * 실제 캐시 프록시가 붙도록 작은 Spring 컨텍스트를 띄운다.
 */
@SpringJUnitConfig(StockServiceCacheTest.Config.class)
@TestPropertySource(properties = {
        "api.data.serviceKey=dummy",
        "api.stock.price.url=https://example.invalid/price",
        "notify.complete.email=ops@example.invalid"
})
@DisplayName("StockService 캐시 비우기")
class StockServiceCacheTest {

    @Configuration
    @EnableCaching
    @Import(StockService.class)
    static class Config {
        @Bean
        CacheManager cacheManager() {
            return new ConcurrentMapCacheManager("latestPrices");
        }
    }

    // 공공데이터 API 가 "그날 데이터 없음"을 돌려준 경우(빈 목록)
    private static final String EMPTY_BODY = "{\"response\":{\"body\":{\"totalCount\":0,\"items\":{\"item\":[]}}}}";

    @MockitoBean private StockDao stockDao;
    @MockitoBean private EmailService emailService;
    @MockitoBean private HttpClient httpClient;

    @Autowired private StockService stockService;
    @Autowired private CacheManager cacheManager;

    @BeforeEach
    void setUp() throws Exception {
        cacheManager.getCacheNames().forEach(name -> cacheManager.getCache(name).clear());
        @SuppressWarnings("unchecked")
        HttpResponse<String> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(200);
        when(response.body()).thenReturn(EMPTY_BODY);
        doReturn(response).when(httpClient).send(any(), any());
    }

    @Test
    @DisplayName("[회귀] 하루치 수집(saveStockPrices) 뒤에는 최신 시세 캐시를 다시 DB 에서 읽는다")
    void saveStockPrices_evictsLatestPrices() throws Exception {
        stockService.getLatestPrices();
        stockService.getLatestPrices();
        verify(stockDao, times(1)).selectLatestPrices();

        stockService.saveStockPrices("20261130");

        stockService.getLatestPrices();
        verify(stockDao, times(2)).selectLatestPrices();
    }

    @Test
    @DisplayName("[회귀] 전체 종목 수집(collectAllHistory) 뒤에는 최신 시세 캐시를 다시 DB 에서 읽는다")
    void collectAllHistory_evictsLatestPrices() {
        StockItemDto item = new StockItemDto();
        item.setTicker("005930");
        when(stockDao.selectAllItems()).thenReturn(List.of(item));

        stockService.getLatestPrices();
        stockService.getLatestPrices();
        verify(stockDao, times(1)).selectLatestPrices();

        // 이 컨텍스트에는 @EnableAsync 가 없어 @Async 메소드가 같은 스레드에서 끝까지 돈다.
        stockService.collectAllHistory("20261101", "20261130", 0, false);

        stockService.getLatestPrices();
        verify(stockDao, times(2)).selectLatestPrices();
    }

    @Test
    @DisplayName("[보안] 종목별 전체 이력은 메모리에 캐시하지 않는다(비로그인 요청으로 서버 메모리를 채우지 못하게)")
    void priceByTicker_notCached() {
        when(stockDao.selectPriceByTicker("005930")).thenReturn(List.of(new StockPriceDto()));

        stockService.getPriceByTicker("005930");
        stockService.getPriceByTicker("005930");

        verify(stockDao, times(2)).selectPriceByTicker("005930");
    }
}
