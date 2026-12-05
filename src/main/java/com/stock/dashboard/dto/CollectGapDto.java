package com.stock.dashboard.dto;

/** 수집 누락 점검 한 줄(GET /api/admin/collect/gaps). basDt 는 yyyyMMdd, ratio 는 가장 많은 날 대비 비율. */
public record CollectGapDto(String basDt, long count, double ratio, boolean missing) {}
