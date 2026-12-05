package com.stock.dashboard.dto;

/** 최근 1시간 AI 분석 사용 횟수와 한도(GET /api/ai/usage). */
public record AiUsageDto(int used, int limit, int windowMinutes) {}
