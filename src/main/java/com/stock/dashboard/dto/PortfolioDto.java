package com.stock.dashboard.dto;

import lombok.Data;

@Data
public class PortfolioDto {
    private int    portfolioId;
    private int    userId;
    private int    itemId;    // STOCK_ITEM.ITEM_ID
    private String ticker;     // 조회할 때 STOCK_ITEM 에서
    private String stockName;  // 조회할 때 STOCK_ITEM 에서(입력값은 쓰지 않는다)
    private double quantity;   // 보유 수량 (소수점 가능)
    private long   buyPrice;   // 매수가 (원)
    private String buyDate;    // yyyyMMdd
    private String createdAt;
}
