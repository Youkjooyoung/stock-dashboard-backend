package com.stock.dashboard.service;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.stock.dashboard.dao.PortfolioDao;
import com.stock.dashboard.dao.StockDao;
import com.stock.dashboard.dao.UserDao;
import com.stock.dashboard.validation.InputValidator;
import com.stock.dashboard.dto.PortfolioDto;
import com.stock.dashboard.dto.StockItemDto;
import com.stock.dashboard.dto.UserDto;
import com.stock.dashboard.exception.BusinessException;

import lombok.RequiredArgsConstructor;

/** 보유 종목(포트폴리오) 관리. 항상 로그인한 본인의 userId 로만 조회·삭제한다. */
@Service
@RequiredArgsConstructor
public class PortfolioService {

    // 서버 JVM 시간대(UTC 등)와 상관없이 한국 날짜로 "오늘"을 판단한다.
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final PortfolioDao portfolioDao;
    private final StockDao     stockDao;
    private final UserDao      userDao;
    private final UserService  userService;

    private static final double  MAX_QUANTITY    = 99_999_999.99;  // QUANTITY DECIMAL(10,2)
    private static final int     MAX_ITEMS       = 100;

    public List<PortfolioDto> getMyPortfolio(String email) {
        UserDto user = userService.getUser(email);
        return portfolioDao.selectByUserId(user.getUserId());
    }

    /**
     * 보유 종목 추가. DB 컬럼 범위를 넘는 값은 500 대신 안내 메시지로 막는다.
     * 수집 중인 종목(STOCK_ITEM)만 담을 수 있다. 종목명은 입력값이 아니라 STOCK_ITEM 값을 쓴다.
     */
    @Transactional
    public void addPortfolio(String email, PortfolioDto dto) {
        UserDto user = userService.getUser(email);
        if (dto.getTicker() == null || !InputValidator.isTicker(dto.getTicker().toUpperCase()))
            throw new BusinessException("종목코드 형식이 올바르지 않습니다.");
        StockItemDto item = stockDao.selectItemByTicker(dto.getTicker().toUpperCase());
        if (item == null)
            throw new BusinessException("수집 중인 종목만 담을 수 있습니다. 종목 검색에서 골라 주십시오.");
        if (!(dto.getQuantity() > 0) || dto.getQuantity() > MAX_QUANTITY)
            throw new BusinessException("보유수량이 올바르지 않습니다.");
        // QUANTITY 는 DECIMAL(10,2). 0.001 은 0.00 으로 반올림돼 CHECK(>0) 위반 500 이 났다.
        if (java.math.BigDecimal.valueOf(dto.getQuantity()).stripTrailingZeros().scale() > 2)
            throw new BusinessException("보유수량은 소수 둘째 자리까지 입력할 수 있습니다.");
        if (dto.getBuyPrice() <= 0 || dto.getBuyPrice() > Integer.MAX_VALUE)
            throw new BusinessException("매수가가 올바르지 않습니다.");
        if (!isPastOrToday(dto.getBuyDate()))
            throw new BusinessException("매수일은 오늘 이전의 실제 날짜(YYYYMMDD)로 입력해 주십시오.");
        // 회원 행을 잠근 뒤 세서, 동시에 여러 번 보내도 상한을 넘지 않는다(가격 알림과 같은 방식).
        userDao.lockUser(user.getUserId());
        if (portfolioDao.countByUserId(user.getUserId()) >= MAX_ITEMS)
            throw new BusinessException("보유 종목은 최대 " + MAX_ITEMS + "개까지 등록할 수 있습니다.");

        dto.setUserId(user.getUserId());
        dto.setItemId(item.getItemId());
        portfolioDao.insertPortfolio(dto);
    }

    private static boolean isPastOrToday(String yyyymmdd) {
        if (yyyymmdd == null) return false;
        try {
            return !LocalDate.parse(yyyymmdd, DateTimeFormatter.BASIC_ISO_DATE).isAfter(LocalDate.now(SEOUL));
        } catch (DateTimeParseException e) {
            return false;
        }
    }

    public void deletePortfolio(String email, int portfolioId) {
        UserDto user = userService.getUser(email);
        portfolioDao.deletePortfolio(portfolioId, user.getUserId());
    }
}
