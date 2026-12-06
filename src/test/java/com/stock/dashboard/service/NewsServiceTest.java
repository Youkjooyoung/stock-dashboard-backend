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

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import com.stock.dashboard.exception.BusinessException;

@DisplayName("뉴스: 네이버 오류 응답 캐시·검색 한도")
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
    @DisplayName("네이버가 실패하고 저장된 결과도 없으면 빈 목록이 아니라 503, 다음 호출은 네이버를 다시 불러 결과를 받는다")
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

        assertThatThrownBy(() -> service.getStockNews("삼성전자", 5, "1.1.1.1"))
                .hasMessage("뉴스를 불러오지 못했습니다. 잠시 후 다시 시도해 주십시오.")
                .extracting(e -> ((BusinessException) e).getStatus())
                .isEqualTo(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(service.getStockNews("삼성전자", 5, "1.1.1.1")).hasSize(1);
    }

    private NewsService serviceReturningOk(HttpClient httpClient) throws Exception {
        NewsService service = new NewsService(httpClient);
        ReflectionTestUtils.setField(service, "newsUrl", "https://example.test/news");
        ReflectionTestUtils.setField(service, "clientId", "id");
        ReflectionTestUtils.setField(service, "clientSecret", "secret");
        HttpResponse<String> ok = response(200,
                "{\"items\":[{\"title\":\"t\",\"link\":\"https://n.test/1\",\"description\":\"d\",\"pubDate\":\"p\"}]}");
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(ok);
        return service;
    }

    @Test
    @SuppressWarnings("unchecked")
    @DisplayName("[보안] 한 IP 가 매번 다른 검색어로 네이버 한도를 다 쓰지 못한다(같은 IP 6번째부터 빈 목록, 다른 IP 는 계속 조회)")
    void perIpLimit_protectsGlobalQuota() throws Exception {
        HttpClient httpClient = mock(HttpClient.class);
        NewsService service = serviceReturningOk(httpClient);

        for (int i = 0; i < 5; i++) {
            assertThat(service.getStockNews("검색어" + i, 5, "6.6.6.6")).hasSize(1);
        }
        assertThat(service.getStockNews("검색어5", 5, "6.6.6.6")).isEmpty();
        assertThat(service.getStockNews("삼성전자", 5, "1.2.3.4")).hasSize(1);
        verify(httpClient, times(6)).send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class));
    }

    @Test
    @DisplayName("[보안] 너무 긴 검색어는 거부한다")
    void longQuery_rejected() {
        NewsService service = new NewsService(mock(HttpClient.class));

        assertThatThrownBy(() -> service.getStockNews("가".repeat(NewsService.MAX_QUERY_LENGTH + 1), 5, "1.1.1.1"))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    @SuppressWarnings("unchecked")
    @DisplayName("뉴스 제목의 <b> 태그는 지우고 엔티티는 한 번만 푼다(&amp;lt; 가 < 로 두 번 풀리지 않음)")
    void cleanHtml_decodesOnce() throws Exception {
        HttpClient httpClient = mock(HttpClient.class);
        NewsService service = new NewsService(httpClient);
        ReflectionTestUtils.setField(service, "newsUrl", "https://example.test/news");
        ReflectionTestUtils.setField(service, "clientId", "id");
        ReflectionTestUtils.setField(service, "clientSecret", "secret");
        HttpResponse<String> ok = response(200,
                "{\"items\":[{\"title\":\"<b>삼성</b> &amp;lt;b&amp;gt; &quot;A&amp;B&quot;\",\"link\":\"l\",\"description\":\"d\",\"pubDate\":\"p\"}]}");
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(ok);

        assertThat(service.getStockNews("삼성", 5, "1.1.1.1").get(0).getTitle()).isEqualTo("삼성 &lt;b&gt; \"A&B\"");
    }
}
