package com.stock.dashboard.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.stock.dashboard.dto.SignalDto;
import com.stock.dashboard.dto.StockPriceDto;

@DisplayName("오늘의 시그널 계산")
class SignalServiceTest {

    private static final LocalDate START = LocalDate.of(2026, 9, 1);
    private static final long NORMAL_VOLUME = 20_000;

    private static String day(int i) {
        return START.plusDays(i).format(DateTimeFormatter.BASIC_ISO_DATE);
    }

    /** 종목 하나의 시세(종가 순서대로, 거래량은 모두 NORMAL_VOLUME). 마지막 날이 기준일이다. */
    private static List<StockPriceDto> series(int itemId, long... closes) {
        List<StockPriceDto> rows = new ArrayList<>();
        for (int i = 0; i < closes.length; i++) {
            StockPriceDto p = new StockPriceDto();
            p.setItemId(itemId);
            p.setBasDt(day(i));
            p.setClpr(closes[i]);
            p.setTrqu(NORMAL_VOLUME);
            rows.add(p);
        }
        return rows;
    }

    private static StockPriceDto latest(List<StockPriceDto> rows) {
        StockPriceDto last = rows.get(rows.size() - 1);
        StockPriceDto p = new StockPriceDto();
        p.setItemId(last.getItemId());
        p.setBasDt(last.getBasDt());
        p.setClpr(last.getClpr());
        p.setSrtnCd("T" + last.getItemId());
        p.setItmsNm("종목" + last.getItemId());
        p.setMrktCtg("KOSPI");
        return p;
    }

    private static List<SignalDto> run(List<StockPriceDto> rows, Map<Integer, long[]> range) {
        return SignalService.calculate(List.of(latest(rows)), rows, range);
    }

    private static List<String> types(List<SignalDto> signals) {
        return signals.stream().map(SignalDto::type).toList();
    }

    private static long[] flat(int days, long price) {
        long[] closes = new long[days];
        Arrays.fill(closes, price);
        return closes;
    }

    @Test
    @DisplayName("5거래일 연속 오르면 연속 상승, 4일이면 아니다")
    void streak() {
        List<SignalDto> five = run(series(1, 100, 101, 102, 103, 104, 105), Map.of());
        assertThat(types(five)).containsExactly("UP_STREAK");
        assertThat(five.get(0).value()).isEqualTo(5);
        assertThat(five.get(0).changeRate()).isEqualTo(0.96); // 104 → 105

        assertThat(run(series(1, 100, 100, 101, 102, 103, 104), Map.of())).isEmpty();
        assertThat(types(run(series(1, 110, 109, 108, 107, 106, 105), Map.of()))).containsExactly("DOWN_STREAK");
    }

    @Test
    @DisplayName("거래량이 직전 20일 평균의 3배 이상이면 급증, 평균이 1만 주 미만이면 뺀다")
    void volumeSurge() {
        List<StockPriceDto> rows = series(1, flat(21, 1000));
        rows.get(20).setTrqu(NORMAL_VOLUME * 3);
        List<SignalDto> surge = run(rows, Map.of());
        assertThat(types(surge)).containsExactly("VOLUME_SURGE");
        assertThat(surge.get(0).value()).isEqualTo(3.0);

        List<StockPriceDto> thin = series(1, flat(21, 1000));
        thin.forEach(p -> p.setTrqu(5_000));
        thin.get(20).setTrqu(50_000);
        assertThat(run(thin, Map.of())).isEmpty();
    }

    @Test
    @DisplayName("직전 1년 최고가 이상이면 52주 신고가, 거래일이 200일 미만이면 판단하지 않는다")
    void week52() {
        List<StockPriceDto> high = series(1, 900, 1000);
        assertThat(types(run(high, Map.of(1, new long[] {1000, 500, 200})))).containsExactly("NEW_HIGH_52W");
        assertThat(run(high, Map.of(1, new long[] {1000, 500, 199}))).isEmpty();

        List<StockPriceDto> low = series(1, 600, 500);
        assertThat(types(run(low, Map.of(1, new long[] {1000, 500, 250})))).containsExactly("NEW_LOW_52W");
    }

    @Test
    @DisplayName("20일 이동평균이 오늘 60일 이동평균을 뚫으면 골든·데드크로스")
    void cross() {
        long[] up = Arrays.copyOf(flat(60, 100), 61);
        up[60] = 120;
        assertThat(types(run(series(1, up), Map.of()))).containsExactly("GOLDEN_CROSS");

        long[] down = Arrays.copyOf(flat(60, 100), 61);
        down[60] = 80;
        assertThat(types(run(series(1, down), Map.of()))).containsExactly("DEAD_CROSS");

        assertThat(run(series(1, flat(61, 100)), Map.of())).isEmpty();
    }

    @Test
    @DisplayName("하루 등락이 가격제한폭(30%)을 넘은 종목은 기준가가 바뀐 것이라 뺀다(거래 재개 1,020 → 3,885)")
    void priceBaseChangeSkipped() {
        List<StockPriceDto> resumed = series(1, 1020, 1020, 3885);
        assertThat(run(resumed, Map.of(1, new long[] {3350, 900, 250}))).isEmpty();

        List<StockPriceDto> limitUp = series(1, 1000, 1300); // 상한가(+30%)는 정상 거래라 남긴다
        assertThat(types(run(limitUp, Map.of(1, new long[] {1200, 900, 250})))).containsExactly("NEW_HIGH_52W");
    }

    @Test
    @DisplayName("기준일 거래량이 0(거래정지)이면 뺀다(고가 0이 쌓여 직전 최고 0원 신고가로 잡혔다)")
    void haltedItemSkipped() {
        Map<Integer, long[]> range = Map.of(1, new long[] {0, 0, 250});
        List<StockPriceDto> halted = series(1, 4200, 4200);
        halted.get(1).setTrqu(0);
        assertThat(run(halted, range)).isEmpty();

        assertThat(types(run(series(1, 4200, 4200), range))).containsExactly("NEW_HIGH_52W"); // 거래가 있으면 그대로 계산
    }

    @Test
    @DisplayName("기준일에 시세가 없는 종목(거래정지 등)은 뺀다")
    void staleItemSkipped() {
        List<StockPriceDto> rows = series(1, 100, 101, 102, 103, 104, 105);
        StockPriceDto info = latest(rows);
        info.setBasDt(day(10)); // 다른 종목들의 기준일은 더 뒤
        assertThat(SignalService.calculate(List.of(info), rows, Map.of())).isEmpty();
    }

    @Test
    @DisplayName("종류마다 상위 20개만, 정한 순서대로(신고가는 등락률 큰 순)")
    void topNSorted() {
        List<StockPriceDto> latest = new ArrayList<>();
        List<StockPriceDto> recent = new ArrayList<>();
        Map<Integer, long[]> range = new java.util.HashMap<>();
        IntStream.rangeClosed(1, 25).forEach(id -> {
            List<StockPriceDto> rows = series(id, 1000, 1000 + id);
            recent.addAll(rows);
            latest.add(latest(rows));
            range.put(id, new long[] {1000, 500, 250});
        });

        List<SignalDto> signals = SignalService.calculate(latest, recent, range);
        assertThat(signals).hasSize(SignalService.TOP_N);
        assertThat(signals.get(0).itemId()).isEqualTo(25);
        assertThat(signals.get(19).itemId()).isEqualTo(6);
    }
}
