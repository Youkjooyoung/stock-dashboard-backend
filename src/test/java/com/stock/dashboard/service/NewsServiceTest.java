package com.stock.dashboard.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

@DisplayName("뉴스: 네이버 오류 응답은 캐시하지 않는다")
class NewsServiceTest {

    @SuppressWarnings("unchecked")
    private HttpResponse<String> response(int status, String body) {
        HttpResponse<String> res = mock(HttpResponse.class);
        when(res.statusCode()).thenReturn(status);
        when(res.body()).thenReturn(body);
        return res;
    }

    @Test
    @SuppressWarnings("unchecked")
    @DisplayName("429 응답 뒤 다음 호출은 빈 캐시가 아니라 네이버를 다시 불러 결과를 받는다")
    void errorResponseIsNotCached() throws Exception {
        HttpClient httpClient = mock(HttpClient.class);
        NewsService service = new NewsService(httpClient);
        ReflectionTestUtils.setField(service, "newsUrl", "https://example.test/news");
        ReflectionTestUtils.setField(service, "clientId", "id");
        ReflectionTestUtils.setField(service, "clientSecret", "secret");
        HttpResponse<String> limited = response(429, "");
        HttpResponse<String> ok = response(200,
                "{\"items\":[{\"title\":\"t\",\"link\":\"https://n.test/1\",\"description\":\"d\",\"pubDate\":\"p\"}]}");
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(limited, ok);

        assertThat(service.getStockNews("삼성전자", 5)).isEmpty();
        assertThat(service.getStockNews("삼성전자", 5)).hasSize(1);
    }
}
