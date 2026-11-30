package com.stock.dashboard.service;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;

import com.stock.dashboard.dao.StockDao;
import com.stock.dashboard.exception.BusinessException;

import lombok.RequiredArgsConstructor;

/**
 * 시세 수집 누락 점검. 최근 평일별 저장 건수를 보고 빠진 날짜를 알려 준다.
 * 다시 수집은 기존 POST /api/stock/collect?basDt= 로 한다. 자동화(RPA)는 이 두 API 를 매일 부르면 된다.
 */
@Service
@RequiredArgsConstructor
public class CollectMonitorService {

    static final double MISSING_RATIO = 0.9;
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final DateTimeFormatter BAS_DT = DateTimeFormatter.BASIC_ISO_DATE;

    private final StockDao stockDao;

    public List<Map<String, Object>> gaps(int days) {
        if (days < 7 || days > 90) throw new BusinessException("기간은 7~90일로 지정해 주세요.");
        Map<String, Long> counts = new HashMap<>();
        for (Map<String, Object> row : stockDao.countPricesByDate(days)) {
            counts.put(String.valueOf(row.get("basDt")), ((Number) row.get("cnt")).longValue());
        }
        return computeGaps(counts, LocalDate.now(SEOUL), days);
    }

    /**
     * 오늘 이전 days 일 중 평일만 최근순으로. 건수가 0 이거나 가장 많은 날의 90% 미만이면 누락.
     * shortcut: 공휴일도 평일이면 누락으로 보인다. 휴장일 달력이 생기면 그 날은 뺀다.
     */
    static List<Map<String, Object>> computeGaps(Map<String, Long> counts, LocalDate today, int days) {
        long max = counts.values().stream().mapToLong(Long::longValue).max().orElse(0);
        List<Map<String, Object>> result = new ArrayList<>();
        for (int i = 1; i <= days; i++) {
            LocalDate d = today.minusDays(i);
            if (d.getDayOfWeek() == DayOfWeek.SATURDAY || d.getDayOfWeek() == DayOfWeek.SUNDAY) continue;
            String basDt = d.format(BAS_DT);
            long cnt = counts.getOrDefault(basDt, 0L);
            double ratio = max == 0 ? 0 : (double) cnt / max;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("basDt", basDt);
            row.put("count", cnt);
            row.put("ratio", Math.round(ratio * 1000) / 1000.0);
            row.put("missing", cnt == 0 || ratio < MISSING_RATIO);
            result.add(row);
        }
        return result;
    }
}
