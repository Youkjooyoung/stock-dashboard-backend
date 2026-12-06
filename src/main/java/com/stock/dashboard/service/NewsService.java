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
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.stock.dashboard.config.HttpClientConfig;
import com.stock.dashboard.dto.NewsDto;
import com.stock.dashboard.exception.BusinessException;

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
    // 비로그인 공개 API 라, 한 사람이 매번 다른 검색어로 전역 한도를 다 써 다른 사용자 뉴스를 비우지 못하게 IP 별로도 제한한다.
    // shortcut: 키는 접속한 IP 수만큼 메모리에 남는다(서버 한 대 기준). 서버를 늘리면 Redis 같은 공용 저장소로 옮긴다.
    private final RequestLimiter ipLimiter = new RequestLimiter(5, Duration.ofMinutes(1), Clock.systemUTC());
    static final int MAX_QUERY_LENGTH = 50;

    private final HttpClient   httpClient;
    private final ObjectMapper mapper = new ObjectMapper();

    @Value("${naver.client-id}")     private String clientId;
    @Value("${naver.client-secret}") private String clientSecret;
    @Value("${naver.news-url}")      private String newsUrl;

    public List<NewsDto> getStockNews(String query, int display, String clientIp) throws Exception {
        if (query == null || query.isBlank() || query.length() > MAX_QUERY_LENGTH)
            throw new BusinessException("검색어는 1~" + MAX_QUERY_LENGTH + "자로 입력해 주십시오.");
        int safeDisplay = Math.max(1, Math.min(display, MAX_DISPLAY));
        String key = query + "|" + safeDisplay;
        Cached cached = cache.get(key);
        if (cached != null && cached.at().isAfter(Instant.now().minus(CACHE_TTL))) return cached.items();
        if (!ipLimiter.tryAcquire(clientIp)) {
            log.warn("[뉴스] IP 별 검색 한도 초과, 저장된 결과로 응답");
            return cached != null ? cached.items() : List.of();
        }
        if (!upstreamLimiter.tryAcquire("naver")) {
            log.warn("[뉴스] 네이버 호출 한도 초과, 저장된 결과로 응답");
            return cached != null ? cached.items() : List.of();
        }
        List<NewsDto> items;
        try {
            items = fetchNews(query, safeDisplay);
        } catch (Exception e) {
            // 네이버 연결 실패·시간 초과면 저장된 결과로 응답한다. 저장된 결과도 없으면 빈 목록(뉴스 없음)으로 오해하지 않게 503 으로 알린다.
            log.warn("[뉴스] 네이버 검색 호출 실패: {}", e.getMessage());
            if (cached != null) return cached.items();
            throw new BusinessException(HttpStatus.SERVICE_UNAVAILABLE, "뉴스를 불러오지 못했습니다. 잠시 후 다시 시도해 주십시오.");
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
        // 빈 목록을 돌려주면 그 빈 목록이 5분간 캐시돼 저장된 정상 결과를 덮는다. 예외로 넘겨 호출부가 저장된 결과로 응답하게 한다.
        if (response.statusCode() != 200)
            throw new IllegalStateException("네이버 검색 API status=" + response.statusCode());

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
        // 태그(<b> 강조)를 지운 뒤 엔티티를 푼다. &amp; 를 맨 마지막에 풀어야 "&amp;lt;" 가 "<" 로 두 번 풀리지 않는다.
        return text.replaceAll("<[^>]*>", "")
                   .replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">")
                   .replace("&apos;", "'").replace("&amp;", "&");
    }
}