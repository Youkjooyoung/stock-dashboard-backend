package com.stock.dashboard.service;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.stock.dashboard.dao.PriceAlertDao;
import com.stock.dashboard.dao.StockDao;
import com.stock.dashboard.dao.UserDao;
import com.stock.dashboard.dto.PriceAlertDto;
import com.stock.dashboard.dto.StockItemDto;
import com.stock.dashboard.dto.StockPriceDto;
import com.stock.dashboard.dto.UserDto;
import com.stock.dashboard.exception.BusinessException;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/** 목표가 알림과 급등락 알림. 조건을 만족하면 그 사용자에게만 웹소켓으로 보낸다. */
@Slf4j
@Service
@RequiredArgsConstructor
public class PriceAlertService {

    private static final double BIG_MOVE_PERCENT = 10;
    // 사용자당 아직 울리지 않은 알림 수 상한. 매분 검사하므로 무제한이면 스케줄러가 밀린다.
    private static final int    MAX_ACTIVE_ALERTS = 50;
    private static final long   MAX_TARGET_PRICE  = 1_000_000_000L;
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final PriceAlertDao         alertDao;
    private final SimpMessagingTemplate messagingTemplate;
    private final StockDao              stockDao;
    private final UserDao               userDao;
    private final UserService           userService;

    /**
     * 목표가 알림 등록. 종목 ID·이름은 요청 값이 아니라 DB 의 종목 정보로 채운다.
     * 회원 행을 잠근 뒤 개수를 세서, 동시에 여러 번 보내도 상한을 넘지 않는다.
     */
    @Transactional
    public void addAlert(String email, PriceAlertDto dto) {
        UserDto user = userService.getUser(email);
        if (!"ABOVE".equals(dto.getAlertType()) && !"BELOW".equals(dto.getAlertType()))
            throw new BusinessException("알림 조건이 올바르지 않습니다.");
        if (dto.getTargetPrice() <= 0 || dto.getTargetPrice() > MAX_TARGET_PRICE)
            throw new BusinessException("목표가가 올바르지 않습니다.");
        StockItemDto item = dto.getTicker() != null ? stockDao.selectItemByTicker(dto.getTicker()) : null;
        if (item == null) throw new BusinessException("존재하지 않는 종목입니다.");
        userDao.lockUser(user.getUserId());
        if (alertDao.countActiveByUserId(user.getUserId()) >= MAX_ACTIVE_ALERTS)
            throw new BusinessException("알림은 최대 " + MAX_ACTIVE_ALERTS + "개까지 등록할 수 있습니다.");

        dto.setUserId(user.getUserId());
        dto.setItemId(item.getItemId());
        alertDao.insertAlert(dto);
    }

    /**
     * 아직 울리지 않은 목표가 알림을 모두 검사한다(StockScheduler 가 1분마다 호출).
     * 최신 종가가 목표가 이상(ABOVE)/이하(BELOW)가 되면 한 번만 울리고 IS_TRIGGERED 를 'Y' 로 바꾼다.
     * 알림 하나가 실패해도 나머지는 계속 검사한다.
     */
    public void checkAlerts() {
        try {
            List<PriceAlertDto> alerts = alertDao.selectActiveAlerts();
            if (alerts.isEmpty()) return;

            // 알림이 걸린 종목들의 최신 거래일 종가를 한 번의 쿼리로 읽는다(예전에는 종목마다 전체 이력을 매분 읽었다).
            List<Integer> itemIds = alerts.stream().map(PriceAlertDto::getItemId).distinct().toList();
            Map<Integer, Long> latestPrice = new HashMap<>();
            for (StockPriceDto p : stockDao.selectLatestPricesByItemIds(itemIds)) {
                latestPrice.put(p.getItemId(), p.getClpr());
            }
            for (PriceAlertDto alert : alerts) {
                try {
                    Long currentPrice = latestPrice.get(alert.getItemId());
                    if (currentPrice == null) continue;

                    boolean triggered =
                        ("ABOVE".equals(alert.getAlertType()) && currentPrice >= alert.getTargetPrice()) ||
                        ("BELOW".equals(alert.getAlertType()) && currentPrice <= alert.getTargetPrice());

                    // 그사이 지워졌거나 이미 울린 알림(행이 안 바뀜)은 보내지 않는다.
                    if (triggered && alertDao.triggerAlert(alert.getAlertId()) == 1) {
                        sendAlert(alert.getUserEmail(), Map.of(
                            "type",         "PRICE_ALERT",
                            "ticker",       alert.getTicker(),
                            "stockName",    alert.getStockName(),
                            "targetPrice",  alert.getTargetPrice(),
                            "currentPrice", currentPrice,
                            "alertType",    alert.getAlertType()
                        ));
                        log.info("[price-alert] triggered stockName={}, type={}, targetPrice={}, currentPrice={}",
                            alert.getStockName(), alert.getAlertType(),
                            alert.getTargetPrice(), currentPrice);
                    }
                } catch (Exception e) {
                    log.warn("[price-alert] failed to process alertId={}: {}", alert.getAlertId(), e.getMessage());
                }
            }
        } catch (Exception e) {
            log.warn("[price-alert] failed to load active alerts: {}", e.getMessage());
        }
    }

    /**
     * 장 마감 뒤(평일 16:30) 최신 시세에서 시가 대비 종가가 ±10% 이상 움직인 종목을 찾아,
     * 그 종목을 관심 종목으로 등록한 사용자에게 알린다.
     */
    public void checkBigMoveStocks() {
        try {
            List<StockPriceDto> latest = stockDao.selectLatestPrices();
            // 11시에 직전 평일 시세가 들어온다. 휴장일 다음 날은 최신 날짜가 그대로라 어제 보낸 알림을 또 보내게 된다.
            if (latest.isEmpty() || !isPreviousWeekday(latest.get(0).getBasDt(), LocalDate.now(SEOUL))) return;
            for (StockPriceDto stock : latest) {
                long open  = stock.getMkp();
                long close = stock.getClpr();
                if (open <= 0) continue;

                double rate = ((double)(close - open) / open) * 100;
                if (Math.abs(rate) < BIG_MOVE_PERCENT) continue;

                String direction     = rate > 0 ? "UP" : "DOWN";
                String rateFormatted = String.format("%.2f", rate);

                log.info("[big-move] {} {} {}%", stock.getItmsNm(), direction, rateFormatted);

                Map<String, Object> notification = Map.of(
                    "type",      "BIG_MOVE",
                    "ticker",    stock.getSrtnCd(),
                    "stockName", stock.getItmsNm(),
                    "rate",      rateFormatted,
                    "direction", direction,
                    "close",     close
                );

                userDao.selectUserEmailsByWatchTicker(stock.getSrtnCd())
                       .forEach(email -> sendAlert(email, notification));
            }
        } catch (Exception e) {
            log.warn("[big-move] failed to check stocks: {}", e.getMessage());
        }
    }

    /** basDt(yyyyMMdd)가 today 바로 앞 평일인지. */
    static boolean isPreviousWeekday(String basDt, LocalDate today) {
        LocalDate prev = today.minusDays(1);
        while (prev.getDayOfWeek() == DayOfWeek.SATURDAY || prev.getDayOfWeek() == DayOfWeek.SUNDAY)
            prev = prev.minusDays(1);
        return prev.format(DateTimeFormatter.BASIC_ISO_DATE).equals(basDt);
    }

    public void deleteAlert(String email, int alertId) {
        UserDto user = userService.getUser(email);
        alertDao.deleteAlert(alertId, user.getUserId());
    }

    public List<PriceAlertDto> getMyAlerts(String email) {
        UserDto user = userService.getUser(email);
        return alertDao.selectByUserId(user.getUserId());
    }

    // 본인의 웹소켓 세션(/user/queue/alert)에만 전달된다. 예전 /topic/alert/{userId} 는 누구나 구독할 수 있었다.
    private void sendAlert(String email, Map<String, Object> payload) {
        messagingTemplate.convertAndSendToUser(email, "/queue/alert", payload);
    }
}
