package com.stock.dashboard.dto;

/**
 * 오늘의 시그널 한 건(GET /api/stock/signals).
 * changeRate 는 전일 종가 대비 %, value 는 종류별 값(52주 신고가·신저가: 직전 최고가·최저가, 거래량 급증: 평균 대비 배수,
 * 연속 상승·하락: 일수, 골든·데드크로스: 20일 이동평균).
 */
public record SignalDto(String type, int itemId, String srtnCd, String itmsNm, String mrktCtg,
		long clpr, double changeRate, double value, String basDt) {}
