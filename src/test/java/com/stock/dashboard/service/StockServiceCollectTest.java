package com.stock.dashboard.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.test.util.ReflectionTestUtils;

import com.stock.dashboard.dao.StockDao;

@DisplayName("시세 수집: 시장별 실패 격리, resultCode 확인, 재시도 기준")
class StockServiceCollectTest {

    private static final String EMPTY_OK = "{\"response\":{\"header\":{\"resultCode\":\"00\"},\"body\":{\"totalCount\":0,\"items\":\"\"}}}";

    private final HttpClient httpClient = mock(HttpClient.class);
    private StockService service;

    @BeforeEach
    void setUp() {
        service = new StockService(mock(StockDao.class), mock(EmailService.class), httpClient, new ConcurrentMapCacheManager());
        ReflectionTestUtils.setField(service, "serviceKey", "dummy-key");
        ReflectionTestUtils.setField(service, "priceUrl", "https://example.test/price");
    }

    @SuppressWarnings("unchecked")
    private static HttpResponse<String> response(int status, String body) {
        HttpResponse<String> res = mock(HttpResponse.class);
        when(res.statusCode()).thenReturn(status);
        when(res.body()).thenReturn(body);
        return res;
    }

    @SuppressWarnings("unchecked")
    private void answer(java.util.function.Function<String, HttpResponse<String>> byUri) throws Exception {
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenAnswer(inv -> byUri.apply(((HttpRequest) inv.getArgument(0)).uri().toString()));
    }

    @Test
    @SuppressWarnings("unchecked")
    @DisplayName("KOSPI 가 4xx 로 실패해도 KOSDAQ 은 수집하고, 4xx 는 다시 보내지 않으며, 끝난 뒤 실패를 알린다")
    void kospiFails_kosdaqStillCollected_noRetryOn4xx() throws Exception {
        answer(uri -> uri.contains("mrktCls=KOSPI") ? response(401, "") : response(200, EMPTY_OK));

        assertThatThrownBy(() -> service.saveStockPrices("20261204")).hasMessageContaining("401");

        verify(httpClient, times(2)).send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)); // KOSPI 1번 + KOSDAQ 1번
    }

    @Test
    @DisplayName("HTTP 200 이어도 resultCode 가 00 이 아니면 휴장일이 아니라 실패다")
    void errorResultCode_isFailure() throws Exception {
        answer(uri -> response(200, "{\"response\":{\"header\":{\"resultCode\":\"30\",\"resultMsg\":\"SERVICE KEY IS NOT REGISTERED\"},\"body\":{\"items\":\"\"}}}"));

        assertThatThrownBy(() -> service.saveStockPrices("20261204"))
                .hasMessage("공공데이터 서비스 키가 등록되지 않았거나 만료되었습니다(코드 30).")
                .extracting(e -> ((com.stock.dashboard.exception.BusinessException) e).getStatus())
                .isEqualTo(org.springframework.http.HttpStatus.BAD_GATEWAY);
    }

    @Test
    @DisplayName("4xx 본문의 returnReasonCode 로 실패 이유를 알린다(12 = 주소 폐기)")
    void http4xx_returnReasonCodeInBody() throws Exception {
        answer(uri -> response(400, "<OpenAPI_ServiceResponse><cmmMsgHeader><errMsg>SERVICE ERROR</errMsg>"
                + "<returnAuthMsg>NO_OPENAPI_SERVICE_ERROR</returnAuthMsg><returnReasonCode>12</returnReasonCode>"
                + "</cmmMsgHeader></OpenAPI_ServiceResponse>"));

        assertThatThrownBy(() -> service.saveStockPrices("20261204"))
                .hasMessage("공공데이터 API 주소가 폐기되었거나 없습니다(코드 12).");
    }

    @Test
    @SuppressWarnings("unchecked")
    @DisplayName("종료 중 인터럽트는 삼키지 않고 바로 멈춘다(재시도·다음 시장 없음)")
    void interrupt_stopsImmediately() throws Exception {
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenThrow(new InterruptedException());

        try {
            assertThatThrownBy(() -> service.saveStockPrices("20261204")).isInstanceOf(InterruptedException.class);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted(); // 다음 테스트를 위해 플래그를 지운다
        }
        verify(httpClient, times(1)).send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class));
    }
}
