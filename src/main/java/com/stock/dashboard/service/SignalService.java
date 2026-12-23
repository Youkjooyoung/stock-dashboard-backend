package com.stock.dashboard.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;

import com.stock.dashboard.dao.StockDao;
import com.stock.dashboard.dto.SignalDto;
import com.stock.dashboard.dto.StockPriceDto;

import lombok.RequiredArgsConstructor;

/**
 * 오늘의 시그널: 이미 쌓인 일별 시세로 최신 거래일에 눈에 띄는 종목을 고른다.
 * 하루 한 번만 계산한다(캐시). 시세 수집이 끝나면 StockService 가 캐시를 비운다.
 */
@Service
@RequiredArgsConstructor
public class SignalService {

	static final int RECENT_DAYS = 61;          // 60일 이동평균을 오늘·어제 두 번 내려면 61거래일
	static final int MIN_52W_DAYS = 200;        // 1년(약 250거래일) 중 이만큼은 있어야 52주 신고가·신저가라 부른다
	static final int VOLUME_AVG_DAYS = 20;
	static final double VOLUME_SURGE_RATIO = 3; // 평소의 3배 이상
	static final long MIN_AVG_VOLUME = 10_000;  // 하루 몇백 주 도는 종목은 조금만 거래돼도 몇 배가 되어 뺀다
	static final int MIN_STREAK = 5;            // 일주일(5거래일) 내내
	static final int TOP_N = 20;
	static final double PRICE_LIMIT = 30;       // 하루 가격제한폭(±30%). 넘었다면 거래 재개·액면 변경으로 기준가가 바뀐 것이다

	enum Type {
		NEW_HIGH_52W(byRate().reversed()),
		NEW_LOW_52W(byRate()),
		VOLUME_SURGE(byValue().reversed()),
		UP_STREAK(byValue().reversed().thenComparing(byRate().reversed())),
		DOWN_STREAK(byValue().reversed().thenComparing(byRate())),
		GOLDEN_CROSS(byRate().reversed()),
		DEAD_CROSS(byRate());

		final Comparator<SignalDto> order;
		Type(Comparator<SignalDto> order) { this.order = order; }
	}

	private static Comparator<SignalDto> byRate()  { return Comparator.comparingDouble(SignalDto::changeRate); }
	private static Comparator<SignalDto> byValue() { return Comparator.comparingDouble(SignalDto::value); }

	private final StockDao stockDao;
	private final StockService stockService;

	@Cacheable(value = "signals", sync = true) // 첫 요청이 계산하는 동안 다른 요청은 기다렸다가 같은 결과를 쓴다
	public List<SignalDto> getSignals() {
		Map<Integer, long[]> range = new HashMap<>();
		for (Map<String, Object> row : stockDao.select52wRange()) {
			range.put(((Number) row.get("itemId")).intValue(), new long[] {
					num(row.get("high")), num(row.get("low")), num(row.get("days")) });
		}
		return calculate(stockService.getLatestPrices(), stockDao.selectRecentCloses(RECENT_DAYS), range);
	}

	private static long num(Object v) { return v == null ? 0 : ((Number) v).longValue(); }

	/**
	 * latest: 최신 거래일 시세(이름·시장), recent: 최근 거래일 종가·거래량(종목·날짜순),
	 * range: itemId → {직전 365일 최고가, 최저가, 거래일 수}. 최신 거래일에 시세가 없는 종목은 뺀다.
	 */
	static List<SignalDto> calculate(List<StockPriceDto> latest, List<StockPriceDto> recent, Map<Integer, long[]> range) {
		Map<Integer, StockPriceDto> info = new HashMap<>();
		for (StockPriceDto p : latest) info.put(p.getItemId(), p);

		Map<Integer, List<StockPriceDto>> byItem = new LinkedHashMap<>();
		for (StockPriceDto p : recent) byItem.computeIfAbsent(p.getItemId(), k -> new ArrayList<>()).add(p);

		Map<Type, List<SignalDto>> found = new EnumMap<>(Type.class);
		for (List<StockPriceDto> rows : byItem.values()) {
			StockPriceDto last = rows.get(rows.size() - 1);
			StockPriceDto item = info.get(last.getItemId());
			if (item == null || !item.getBasDt().equals(last.getBasDt())) continue;
			check(rows, range.get(last.getItemId()), item, found);
		}

		List<SignalDto> result = new ArrayList<>();
		found.forEach((type, list) -> list.stream().sorted(type.order).limit(TOP_N).forEach(result::add));
		return result;
	}

	private static void check(List<StockPriceDto> rows, long[] range, StockPriceDto item, Map<Type, List<SignalDto>> found) {
		int n = rows.size();
		// 거래정지(기준일 거래 0주)는 고가가 0으로 쌓여 직전 최고 0원인 52주 신고가로 잡혔다.
		if (rows.get(n - 1).getTrqu() == 0) return;
		// 기준가가 바뀐 종목은 전후 가격을 비교할 수 없어 뺀다(예: 거래정지 1,020원 → 재개 3,885원이 +280% 신고가로 잡혔다).
		// shortcut: 최근 61거래일만 본다. 그 전의 액면 변경은 52주 신고가·신저가를 놓치게 할 뿐 잘못 잡지는 않는다.
		for (int i = 1; i < n; i++) {
			long before = rows.get(i - 1).getClpr();
			if (before > 0 && Math.abs(rows.get(i).getClpr() - before) * 100.0 / before > PRICE_LIMIT) return;
		}
		long close = rows.get(n - 1).getClpr();
		long prev = n >= 2 ? rows.get(n - 2).getClpr() : 0;
		double rate = prev > 0 ? (close - prev) * 100.0 / prev : 0;

		if (range != null && range[2] >= MIN_52W_DAYS) {
			if (close >= range[0]) add(found, Type.NEW_HIGH_52W, item, rate, range[0]);
			if (range[1] > 0 && close <= range[1]) add(found, Type.NEW_LOW_52W, item, rate, range[1]);
		}

		if (n > VOLUME_AVG_DAYS) {
			double avg = 0;
			for (int i = n - 1 - VOLUME_AVG_DAYS; i < n - 1; i++) avg += rows.get(i).getTrqu();
			avg /= VOLUME_AVG_DAYS;
			long volume = rows.get(n - 1).getTrqu();
			if (avg >= MIN_AVG_VOLUME && volume >= avg * VOLUME_SURGE_RATIO) {
				add(found, Type.VOLUME_SURGE, item, rate, Math.round(volume / avg * 10) / 10.0);
			}
		}

		int up = 0, down = 0;
		for (int i = n - 1; i > 0 && rows.get(i).getClpr() > rows.get(i - 1).getClpr(); i--) up++;
		for (int i = n - 1; i > 0 && rows.get(i).getClpr() < rows.get(i - 1).getClpr(); i--) down++;
		if (up >= MIN_STREAK) add(found, Type.UP_STREAK, item, rate, up);
		if (down >= MIN_STREAK) add(found, Type.DOWN_STREAK, item, rate, down);

		if (n >= RECENT_DAYS) {
			double ma20 = average(rows, n, 20), ma60 = average(rows, n, 60);
			double ma20Before = average(rows, n - 1, 20), ma60Before = average(rows, n - 1, 60);
			if (ma20Before <= ma60Before && ma20 > ma60) add(found, Type.GOLDEN_CROSS, item, rate, Math.round(ma20));
			if (ma20Before >= ma60Before && ma20 < ma60) add(found, Type.DEAD_CROSS, item, rate, Math.round(ma20));
		}
	}

	// rows 의 앞 end 개 중 마지막 days 개 종가 평균
	private static double average(List<StockPriceDto> rows, int end, int days) {
		double sum = 0;
		for (int i = end - days; i < end; i++) sum += rows.get(i).getClpr();
		return sum / days;
	}

	private static void add(Map<Type, List<SignalDto>> found, Type type, StockPriceDto item, double rate, double value) {
		found.computeIfAbsent(type, k -> new ArrayList<>()).add(new SignalDto(type.name(), item.getItemId(),
				item.getSrtnCd(), item.getItmsNm(), item.getMrktCtg(), item.getClpr(), Math.round(rate * 100) / 100.0, value, item.getBasDt()));
	}
}
