package com.stock.dashboard.service;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.stock.dashboard.config.HttpClientConfig;
import com.stock.dashboard.dto.NewsDto;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/** 네이버 뉴스 검색 API 를 불러 최신순 뉴스 목록을 돌려준다. */
@Slf4j
@Service
@RequiredArgsConstructor
public class NewsService {

    private static final int MAX_DISPLAY = 20;
    // 누구나 부를 수 있는 API 라 네이버 일일 할당량을 남이 다 쓰지 못하게 한다:
    // 같은 검색은 5분 동안 저장해 둔 결과를 주고(최대 200개), 네이버 호출은 서버 전체에서 1분에 15번까지만 한다.
    private static final Duration CACHE_TTL = Duration.ofMinutes(5);
    private static final int      CACHE_MAX = 200;

    private record Cached(Instant at, List<NewsDto> items) {}

    private final Map<String, Cached> cache = Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Cached> eldest) {
            return size() > CACHE_MAX;
        }
    });
    private final RequestLimiter upstreamLimiter = new RequestLimiter(15, Duration.ofMinutes(1), Clock.systemUTC());

    private final HttpClient   httpClient;
    private final ObjectMapper mapper = new ObjectMapper();

    @Value("${naver.client-id}")     private String clientId;
    @Value("${naver.client-secret}") private String clientSecret;
    @Value("${naver.news-url}")      private String newsUrl;

    public List<NewsDto> getStockNews(String query, int display) throws Exception {
        int safeDisplay = Math.max(1, Math.min(display, MAX_DISPLAY));
        String key = query + "|" + safeDisplay;
        Cached cached = cache.get(key);
        if (cached != null && cached.at().isAfter(Instant.now().minus(CACHE_TTL))) return cached.items();
        if (!upstreamLimiter.tryAcquire("naver")) {
            log.warn("[뉴스] 네이버 호출 한도 초과, 저장된 결과로 응답");
            return cached != null ? cached.items() : List.of();
        }
        List<NewsDto> items;
        try {
            items = fetchNews(query, safeDisplay);
        } catch (Exception e) {
            // 뉴스는 부가 정보라 네이버 연결 실패·시간 초과도 500 대신 저장된 결과나 빈 목록으로 응답한다.
            log.warn("[뉴스] 네이버 검색 호출 실패: {}", e.getMessage());
            return cached != null ? cached.items() : List.of();
        }
        cache.put(key, new Cached(Instant.now(), items));
        return items;
    }

    private List<NewsDto> fetchNews(String query, int safeDisplay) throws Exception {
        String encoded = URLEncoder.encode(query, StandardCharsets.UTF_8);
        URI uri = URI.create(newsUrl + "?query=" + encoded + "&display=" + safeDisplay + "&sort=date");

        HttpRequest request = HttpRequest.newBuilder()
                .uri(uri)
                .timeout(HttpClientConfig.REQUEST_TIMEOUT)
                .header("X-Naver-Client-Id", clientId)
                .header("X-Naver-Client-Secret", clientSecret)
                .GET().build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        // 뉴스는 부가 정보라 실패해도 화면 전체를 오류로 만들지 않고 빈 목록을 돌려준다.
        if (response.statusCode() != 200) {
            log.warn("[뉴스] 네이버 검색 API 실패: status={}", response.statusCode());
            return List.of();
        }

        JsonNode items = mapper.readTree(response.body()).path("items");

        List<NewsDto> list = new ArrayList<>();
        if (items.isArray()) {
            for (JsonNode item : items) {
                NewsDto dto = new NewsDto();
                dto.setTitle(cleanHtml(item.path("title").asText()));
                dto.setOriginallink(item.path("originallink").asText());
                dto.setLink(item.path("link").asText());
                dto.setDescription(cleanHtml(item.path("description").asText()));
                dto.setPubDate(item.path("pubDate").asText());
                list.add(dto);
            }
        }

        log.debug("뉴스 조회: {} - {}건", query, list.size());
        return list;
    }

    private String cleanHtml(String text) {
        return text.replaceAll("<[^>]*>", "")
                   .replaceAll("&quot;", "\"").replaceAll("&amp;", "&")
                   .replaceAll("&lt;",   "<").replaceAll("&gt;",   ">")
                   .replaceAll("&apos;", "'");
    }
}