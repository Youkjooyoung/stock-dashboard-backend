package com.stock.dashboard.service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.web.util.UriComponentsBuilder;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.stock.dashboard.dao.StockDao;
import com.stock.dashboard.dto.StockItemDto;
import com.stock.dashboard.dto.StockPriceDto;
import com.stock.dashboard.exception.BusinessException;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 주가 조회와 수집.
 * 조회는 DB 값을 캐시해서 돌려주고, 수집은 공공데이터포털 "주식시세정보" API 를 불러 DB 에 저장한다.
 * (공공데이터는 전일 종가 기준이라 실시간 시세가 아니다.)
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StockService {

	private static final List<String>     MARKETS       = List.of("KOSPI", "KOSDAQ");
	// 공공데이터 API 는 응답이 느릴 때가 있어 공용 HttpClient 의 기본(10초)보다 길게 기다린다.
	private static final Duration         API_TIMEOUT   = Duration.ofSeconds(20);
	private static final int              MAX_RETRY     = 3;
	private static final long             RETRY_DELAY   = 2000L; // ms, 시도할 때마다 2초·4초로 늘어난다
	private static final int              ROWS_BY_DATE  = 1000;  // 날짜별 전체 종목 조회의 한 페이지 크기
	private static final int              ROWS_BY_TICKER = 9999; // 종목별 기간 조회의 한 페이지 크기

	// 전체 수집 진행 상태 (0 = 대기, 1~N = 처리한 종목 수)
	private final AtomicInteger bulkProgress  = new AtomicInteger(0);
	private volatile int        bulkTotal     = 0;
	private final AtomicReference<String> bulkStatus = new AtomicReference<>("idle"); // idle | running | done

	public record BulkStatusDto(String status, int current, int total) {}

	public BulkStatusDto getBulkStatus() {
		return new BulkStatusDto(bulkStatus.get(), bulkProgress.get(), bulkTotal);
	}

	private final StockDao stockDao;
	private final EmailService emailService;
	private final HttpClient httpClient;
	private final CacheManager cacheManager;
	private final ObjectMapper mapper = new ObjectMapper();
	private final Object       priceWriteLock = new Object();

	@Value("${api.data.serviceKey}")
	private String serviceKey;
	@Value("${api.stock.price.url}")
	private String priceUrl;
	@Value("${notify.complete.email}")
	private String notifyEmail;

	@Cacheable(value = "latestPrices", sync = true) // 수집 직후 캐시가 비었을 때 접속자 전원이 동시에 같은 무거운 조회를 하지 않게
	public List<StockPriceDto> getLatestPrices() {
		return stockDao.selectLatestPrices();
	}

	// 캐시하지 않는다. 로그인 없이 부르는 API 라, 종목마다 전체 이력을 크기 제한 없는 메모리 캐시에 쌓으면
	// 종목 목록을 한 바퀴 도는 것만으로 서버 메모리를 다 쓸 수 있었다. (ITEM_ID, TRADE_DATE) 키로 DB 에서 바로 읽는다.
	public List<StockPriceDto> getPriceByTicker(String ticker) {
		return stockDao.selectPriceByTicker(ticker);
	}

	public List<StockPriceDto> getPriceByTickerAndDate(String ticker, String startDate, String endDate) {
		return stockDao.selectPriceByTickerAndDate(ticker, startDate, endDate);
	}

	/** 하루치(basDt, yyyyMMdd) 코스피·코스닥 전체 종목 시세를 저장한다. 저장 후(중간에 실패해도) 관련 캐시를 모두 비운다. */
	public void saveStockPrices(String basDt) throws Exception {
		Exception failed = null;
		try {
			// 한 시장이 실패해도 다른 시장은 계속 수집하고, 끝난 뒤 실패를 알린다.
			for (String market : MARKETS) {
				try {
					saveStockPricesByMarket(basDt, market);
				} catch (InterruptedException e) {
					throw e; // 서버 종료 중이면 다음 시장으로 넘어가지 않는다
				} catch (Exception e) {
					log.warn("[저장] {} 수집 실패 ({}): {}", market, basDt, e.getMessage());
					if (failed == null) failed = e;
				}
			}
			if (failed != null) throw failed;
		} finally {
			// 실패해도 비워야 해서 @CacheEvict 대신 finally 에서 직접 비운다.
			evictCaches("latestPrices", "signals");
		}
	}

	private void evictCaches(String... names) {
		for (String name : names) {
			Cache cache = cacheManager.getCache(name);
			if (cache != null) cache.clear();
		}
	}

	private void saveStockPricesByMarket(String basDt, String market) throws Exception {
		List<StockPriceDto> list = fetchStockPriceFromApi(basDt, market);

		if (list.isEmpty()) {
			log.info("[저장] API 데이터 없음 — 휴장일이거나 아직 미반영: {} ({})", basDt, market);
			return;
		}

		int inserted = 0;
		int skipped = 0;

		for (StockPriceDto dto : list) {
			try {
				// 처음 보는 종목이면 종목 목록에도 넣는다. 시세가 이미 있으면 0건이 저장된다(중복 무시).
				int affected = savePrice(dto);
				if (affected > 0)
					inserted++;
				else
					skipped++;
			} catch (Exception e) {
				log.warn("저장 실패 - {} ({}): {}", dto.getItmsNm(), market, e.getMessage());
			}
		}

		log.info("[저장] {} 신규: {}건 / 중복스킵: {}건 ({})", market, inserted, skipped, basDt);
	}

	/**
	 * 전체 종목의 과거 시세를 종목별로 수집한다(비동기, 관리자 전용).
	 * fromIndex 부터 시작할 수 있고, skipExisting 이면 이미 그 기간 데이터가 있는 종목은 건너뛴다.
	 * 진행 상황은 getBulkStatus 로 확인한다. 동시에 두 번 실행되지 않는다.
	 */
	@Async
	public void collectAllHistory(String startDate, String endDate, int fromIndex, boolean skipExisting) {
		// 이전 상태가 무엇이든 running 으로 바꾸고, 이미 running 이었으면 그냥 끝낸다.
		if ("running".equals(bulkStatus.getAndSet("running"))) {
			log.warn("[일괄수집] 이미 실행 중");
			return;
		}
		// 중간에 예외가 나도 상태가 running 에 갇혀 다시 실행하지 못하는 일이 없게 한다.
		boolean finished = false;
		try {
			List<StockItemDto> items = stockDao.selectAllItems();

			Set<String> collected = skipExisting
					? new HashSet<>(stockDao.selectCollectedTickers(startDate, endDate))
					: new HashSet<>();

			if (skipExisting) {
				log.info("[일괄수집] 기수집 종목 {}개 스킵 예정", collected.size());
			}

			bulkTotal = items.size();
			bulkProgress.set(fromIndex);
			log.info("[일괄수집] 시작 — 총 {}종목, {}~{}, {}번부터, skipExisting={}", bulkTotal, startDate, endDate, fromIndex, skipExisting);

			for (int i = fromIndex; i < items.size(); i++) {
				StockItemDto item = items.get(i);
				if (!(skipExisting && collected.contains(item.getTicker()))) {
					try {
						collectTickerHistory(item.getTicker(), startDate, endDate);
					} catch (Exception e) {
						log.warn("[일괄수집] 실패 - {}: {}", item.getTicker(), e.getMessage());
					}
				}
				bulkProgress.incrementAndGet();
			}
			finished = true;
		} finally {
			if (!finished) {
				bulkStatus.set("idle");
				log.error("[일괄수집] 중단됨 — 상태를 idle 로 되돌림");
			}
		}
		bulkStatus.set("done");
		log.info("[일괄수집] 완료 — {}종목", bulkTotal);
		try {
			emailService.sendBulkCollectCompleteEmail(notifyEmail, bulkTotal, startDate, endDate);
		} catch (Exception e) {
			log.warn("[일괄수집] 완료 알림 메일 발송 실패: {}", e.getMessage());
		}
	}

	/** 한 종목의 기간(startDate~endDate) 시세를 수집해 저장하고, 새로 저장한 건수를 돌려준다. 끝나면 시세 캐시를 비운다. */
	public int collectTickerHistory(String ticker, String startDate, String endDate) throws Exception {
		try {
			List<StockPriceDto> list = fetchTickerHistoryFromApi(ticker, startDate, endDate);
			if (list.isEmpty()) {
				log.info("[히스토리] 데이터 없음 — ticker: {}, {}~{}", ticker, startDate, endDate);
				return 0;
			}
			int inserted = 0;
			for (StockPriceDto dto : list) {
				try {
					if (savePrice(dto) > 0) inserted++;
				} catch (Exception e) {
					log.warn("[히스토리] 저장 실패 - {}: {}", dto.getItmsNm(), e.getMessage());
				}
			}
			log.info("[히스토리] ticker={} 신규 {}건 저장 ({}~{})", ticker, inserted, startDate, endDate);
			return inserted;
		} finally {
			// collectAllHistory 가 같은 클래스 안에서 부르므로 @CacheEvict 대신 직접 비운다.
			evictCaches("latestPrices", "signals");
		}
	}

	/**
	 * 종목·시세 한 건 저장. 시세 INSERT 는 "같은 날짜가 없을 때만" 넣지만(NOT EXISTS), 기동 백필·11시 수집·관리자 수집이
	 * 동시에 돌면 두 스레드가 함께 "없음"을 보고 둘 다 넣으려 한다. 중복은 유니크 키(UK_STOCK_PRICE_ITEM_DATE, V11)가 막지만
	 * 그러면 뒤 스레드가 키 위반으로 "저장 실패"를 남기므로, 서버 한 대라 저장을 한 줄로 세운다.
	 */
	private int savePrice(StockPriceDto dto) {
		synchronized (priceWriteLock) {
			stockDao.upsertStockItem(dto);
			return stockDao.insertStockPrice(dto);
		}
	}

	// 실패하면 2초, 4초 쉬고 최대 3번까지 다시 시도한다.
	// 4xx(429 제외: 키 만료·잘못된 요청)는 다시 보내도 같아서 바로 실패하고, 종료 중 인터럽트는 삼키지 않는다.
	private String sendWithRetry(URI uri) throws Exception {
		Exception last = new BusinessException(HttpStatus.BAD_GATEWAY, PUBLIC_API_DOWN);
		for (int attempt = 1; attempt <= MAX_RETRY; attempt++) {
			HttpRequest request = HttpRequest.newBuilder()
					.uri(uri)
					.timeout(API_TIMEOUT)
					.GET()
					.build();
			try {
				HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
				int status = response.statusCode();
				if (status >= 200 && status < 300) {
					return response.body();
				}
				last = new BusinessException(HttpStatus.BAD_GATEWAY, status >= 500 || status == 429
						? PUBLIC_API_DOWN : "공공데이터 서버가 요청을 거절했습니다(HTTP " + status + ").");
				if (status >= 400 && status < 500 && status != 429) {
					// 4xx 본문(XML 또는 JSON)의 returnReasonCode 가 실패 이유다. 예: 12 = 주소 폐기(2026-12 V2 전환)
					Matcher reason = RETURN_REASON.matcher(response.body());
					throw reason.find() ? new BusinessException(HttpStatus.BAD_GATEWAY, publicApiError(reason.group(1))) : last;
				}
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw e;
			} catch (java.io.IOException e) {
				last = new BusinessException(HttpStatus.BAD_GATEWAY, PUBLIC_API_DOWN);
			}
			log.warn("[API] 요청 실패 (시도 {}/{}): {}", attempt, MAX_RETRY, last.getClass().getSimpleName()); // 메시지에 serviceKey 가 든 URL 이 섞일 수 있어 클래스 이름만
			if (attempt < MAX_RETRY) Thread.sleep(RETRY_DELAY * attempt);
		}
		throw last;
	}

	static final String PUBLIC_API_DOWN = "공공데이터 서버가 응답하지 않습니다.";
	private static final Pattern RETURN_REASON = Pattern.compile("returnReasonCode\\W*(\\d+)");

	/** 공공데이터포털 공통 resultCode 를 관리자가 바로 알아보는 문구로 바꾼다. */
	static String publicApiError(String resultCode) {
		return switch (resultCode) {
			case "22" -> "공공데이터 일일 호출 한도를 넘었습니다.";
			case "20", "30", "31", "32" -> "공공데이터 서비스 키가 등록되지 않았거나 만료되었습니다(코드 " + resultCode + ").";
			case "10", "11" -> "공공데이터 요청 값이 올바르지 않습니다(코드 " + resultCode + ").";
			case "12" -> "공공데이터 API 주소가 폐기되었거나 없습니다(코드 12).";
			case "01", "02", "04", "05", "99" -> PUBLIC_API_DOWN;
			default -> "공공데이터 서버가 오류를 돌려줬습니다(코드 " + resultCode + ").";
		};
	}

	// 한 종목의 기간 시세 (likeSrtnCd = 종목코드, beginBasDt~endBasDt)
	private List<StockPriceDto> fetchTickerHistoryFromApi(String ticker, String startDate, String endDate) throws Exception {
		UriComponentsBuilder query = UriComponentsBuilder.fromUriString(priceUrl)
				.queryParam("likeSrtnCd", ticker)
				.queryParam("beginBasDt", startDate)
				.queryParam("endBasDt", endDate);
		List<StockPriceDto> result = fetchAllPages(query, ROWS_BY_TICKER);
		log.debug("[히스토리] ticker={} 최종 {}건 수신 ({}~{})", ticker, result.size(), startDate, endDate);
		return result;
	}

	// 하루치 한 시장(KOSPI/KOSDAQ) 전체 종목 시세
	private List<StockPriceDto> fetchStockPriceFromApi(String basDt, String market) throws Exception {
		UriComponentsBuilder query = UriComponentsBuilder.fromUriString(priceUrl)
				.queryParam("basDt", basDt)
				.queryParam("mrktCls", market);
		List<StockPriceDto> result = fetchAllPages(query, ROWS_BY_DATE);
		log.debug("[{}] 최종 수신: {}건 ({})", market, result.size(), basDt);
		return result;
	}

	/**
	 * 공공데이터 API 는 한 번에 numOfRows 건까지만 준다. totalCount 만큼 모일 때까지 pageNo 를 올려 가며 부른다.
	 * 응답 모양: { response: { body: { totalCount, items: { item: [ ... ] } } } }
	 */
	private List<StockPriceDto> fetchAllPages(UriComponentsBuilder query, int rowsPerPage) throws Exception {
		List<StockPriceDto> result = new ArrayList<>();
		int pageNo = 1;

		while (true) {
			// serviceKey 는 이미 인코딩된 값이라 build(true) 로 다시 인코딩하지 않는다.
			URI uri = query.cloneBuilder()
					.queryParam("serviceKey", serviceKey)
					.queryParam("numOfRows", rowsPerPage)
					.queryParam("pageNo", pageNo)
					.queryParam("resultType", "json")
					.build(true).toUri();

			JsonNode response = mapper.readTree(sendWithRetry(uri)).path("response");
			// HTTP 200 이어도 header.resultCode 가 "00" 이 아니면 오류다(빈 items 를 휴장일로 오해하지 않게).
			String resultCode = response.path("header").path("resultCode").asText("");
			if (!resultCode.isEmpty() && !"00".equals(resultCode)) {
				log.warn("[API] 공공데이터 오류 resultCode={}", resultCode);
				throw new BusinessException(HttpStatus.BAD_GATEWAY, publicApiError(resultCode));
			}
			JsonNode body = response.path("body");
			JsonNode items = body.path("items").path("item");

			if (!items.isArray() || items.size() == 0) break;

			for (JsonNode item : items) {
				result.add(mapper.treeToValue(item, StockPriceDto.class));
			}

			int totalCount = body.path("totalCount").asInt(0);
			log.debug("[API] page {} 수신: {}건 / 전체: {}건", pageNo, items.size(), totalCount);
			if (result.size() >= totalCount) break;
			pageNo++;
		}
		return result;
	}
}
