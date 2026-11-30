package com.stock.dashboard.service;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.regex.Pattern;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import com.stock.dashboard.dao.PortfolioDao;
import com.stock.dashboard.dao.UserDao;
import com.stock.dashboard.dto.PortfolioDto;
import com.stock.dashboard.dto.UserDto;
import com.stock.dashboard.exception.BusinessException;

import lombok.RequiredArgsConstructor;

/** 보유 종목(포트폴리오) 관리. 항상 로그인한 본인의 userId 로만 조회·삭제한다. */
@Service
@RequiredArgsConstructor
public class PortfolioService {

    private final PortfolioDao portfolioDao;
    private final UserDao      userDao;

    private static final Pattern TICKER          = Pattern.compile("^[0-9A-Z]{1,20}$");
    private static final int     MAX_NAME_LENGTH = 100;            // stock_name VARCHAR(100)
    private static final double  MAX_QUANTITY    = 99_999_999.99;  // quantity DECIMAL(10,2)
    private static final int     MAX_ITEMS       = 100;

    public List<PortfolioDto> getMyPortfolio(String email) {
        UserDto user = getUser(email);
        return portfolioDao.selectByUserId(user.getUserId());
    }

    /**
     * 보유 종목 추가. DB 컬럼 범위를 넘는 값은 500 대신 안내 메시지로 막는다.
     * 수집하지 않는 종목(해외 등)도 기록할 수 있게 종목 존재 여부는 보지 않는다(화면에 "현재가 없음"으로 나온다).
     */
    public void addPortfolio(String email, PortfolioDto dto) {
        UserDto user = getUser(email);
        if (dto.getTicker() == null || !TICKER.matcher(dto.getTicker().toUpperCase()).matches())
            throw new BusinessException("종목코드는 영문·숫자 1~20자여야 합니다.");
        if (dto.getStockName() == null || dto.getStockName().isBlank() || dto.getStockName().length() > MAX_NAME_LENGTH)
            throw new BusinessException("종목명은 1~" + MAX_NAME_LENGTH + "자여야 합니다.");
        if (!(dto.getQuantity() > 0) || dto.getQuantity() > MAX_QUANTITY)
            throw new BusinessException("보유수량이 올바르지 않습니다.");
        if (dto.getBuyPrice() <= 0 || dto.getBuyPrice() > Integer.MAX_VALUE)
            throw new BusinessException("매수가가 올바르지 않습니다.");
        if (!isPastOrToday(dto.getBuyDate()))
            throw new BusinessException("매수일은 오늘 이전의 실제 날짜(YYYYMMDD)여야 합니다.");
        if (portfolioDao.selectByUserId(user.getUserId()).size() >= MAX_ITEMS)
            throw new BusinessException("보유 종목은 최대 " + MAX_ITEMS + "개까지 등록할 수 있습니다.");

        dto.setUserId(user.getUserId());
        dto.setTicker(dto.getTicker().toUpperCase());
        dto.setStockName(dto.getStockName().trim());
        portfolioDao.insertPortfolio(dto);
    }

    private static boolean isPastOrToday(String yyyymmdd) {
        if (yyyymmdd == null) return false;
        try {
            return !LocalDate.parse(yyyymmdd, DateTimeFormatter.BASIC_ISO_DATE).isAfter(LocalDate.now());
        } catch (DateTimeParseException e) {
            return false;
        }
    }

    public void deletePortfolio(String email, int portfolioId) {
        UserDto user = getUser(email);
        portfolioDao.deletePortfolio(portfolioId, user.getUserId());
    }

    private UserDto getUser(String email) {
        UserDto user = email != null ? userDao.findByEmail(email) : null;
        if (user == null) throw new BusinessException(HttpStatus.UNAUTHORIZED, "사용자 정보를 찾을 수 없습니다. 다시 로그인해주세요.");
        return user;
    }
}
