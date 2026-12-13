package com.stock.dashboard.service;

import java.time.Duration;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.errors.AnthropicException;
import com.anthropic.errors.AnthropicServiceException;
import com.anthropic.models.beta.messages.BetaMessage;
import com.anthropic.models.beta.messages.BetaStopReason;
import com.anthropic.models.beta.messages.MessageCreateParams;
import com.stock.dashboard.exception.BusinessException;

import lombok.extern.slf4j.Slf4j;

/** 화면에서 만든 분석 요청 문장을 Claude API(Anthropic 공식 Java SDK)로 보내고 답변 글을 돌려준다. */
@Slf4j
@Service
public class AiAnalysisService {

    // 답변 생성은 수십 초 걸릴 수 있다. 프론트의 요청 제한 시간(60초)과 맞춘다.
    // SDK 재시도는 끈다(maxRetries 0): timeout 은 시도마다 걸려, 재시도하면 한 요청에 최대 3번 과금되고 프론트는 이미 끊은 뒤였다.
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(60);
    // 출력 상한은 60초 안에 끝날 길이로 둔다. 16000 이면 긴 답변이 생성 도중 시간 초과로 끊겨, 과금되고 한도도 줄었는데 결과는 502 였다.
    private static final long MAX_TOKENS = 4000L;
    // 안전 분류기가 거절하면 서버가 다른 모델로 한 번 더 답하게 한다(fallbacks: default).
    private static final String FALLBACK_BETA = "server-side-fallback-2026-07-01";
    private static final String SYSTEM_PROMPT = """
            You are an AI assistant for a Korean stock dashboard.
            Analyze the user's stock or portfolio data in Korean.
            Write every Korean sentence in the formal polite style ending in -습니다/-ㅂ니다 (합니다체). Never use the -요 ending (해요체).
            Keep the response practical, concise, and educational.
            Do not present the analysis as guaranteed investment advice.
            Always include a brief risk note that market data can change and users should make final decisions themselves.
            """;
    private static final String FAILED = "AI 분석 요청에 실패했습니다. 잠시 후 다시 시도해 주십시오.";
    static final String SUSPENDED = "AI 분석 기능이 현재 중단되었습니다. 이용에 불편을 드려 죄송합니다.";

    private final AnthropicClient client;
    private final String model;

    public AiAnalysisService(
            @Value("${anthropic.api.key:}") String apiKey,
            @Value("${anthropic.model:claude-opus-5-5}") String model) {
        this.model = model;
        this.client = StringUtils.hasText(apiKey)
                ? AnthropicOkHttpClient.builder().apiKey(apiKey).timeout(REQUEST_TIMEOUT).maxRetries(0).build()
                : null;
    }

    // 사용자가 정한 투자 성향을 시스템 프롬프트 끝에 한 줄 붙인다.
    private static final java.util.Map<String, String> STYLE_NOTES = java.util.Map.of(
            "SHORT", "The user prefers short-term trading (days to weeks). Emphasize short-term momentum, volume and risk.",
            "LONG", "The user is a long-term investor (years). Emphasize long-term trend and fundamentals over daily moves.",
            "STABLE", "The user prefers stability and capital preservation. Emphasize downside risk and volatility.");

    public String analyze(String prompt, String investStyle) {
        if (client == null) {
            log.error("ANTHROPIC_API_KEY environment variable is not configured.");
            throw new BusinessException(HttpStatus.SERVICE_UNAVAILABLE, SUSPENDED);
        }

        MessageCreateParams params = MessageCreateParams.builder()
                .model(model)
                .maxTokens(MAX_TOKENS)
                .system(investStyle != null && STYLE_NOTES.containsKey(investStyle)
                        ? SYSTEM_PROMPT + STYLE_NOTES.get(investStyle) + System.lineSeparator()
                        : SYSTEM_PROMPT)
                .addUserMessage(prompt)
                .addBeta(FALLBACK_BETA)
                .fallbacksDefault()
                .build();

        BetaMessage response;
        try {
            response = client.beta().messages().create(params);
        } catch (AnthropicServiceException e) {
            // 키와 본문은 남기지 않는다. 상태 코드와 오류 종류만 남긴다.
            // API 가 오류로 응답한 경우라 과금되지 않는다. 503 이면 컨트롤러가 사용 횟수를 돌려준다.
            log.error("Claude API error: status={} type={}", e.statusCode(), e.type().orElse(null));
            throw new BusinessException(HttpStatus.SERVICE_UNAVAILABLE, messageFor(e.statusCode()));
        } catch (AnthropicException e) {
            log.error("Claude API call failed: {}", e.getClass().getSimpleName());
            throw new BusinessException(HttpStatus.BAD_GATEWAY, FAILED);
        }

        if (response.stopReason().filter(BetaStopReason.REFUSAL::equals).isPresent()) {
            log.warn("Claude declined the analysis request.");
            throw new BusinessException(HttpStatus.UNPROCESSABLE_CONTENT, "이 요청은 분석할 수 없습니다. 질문을 바꿔 다시 시도해 주십시오.");
        }

        String analysis = response.content().stream()
                .flatMap(block -> block.text().stream())
                .map(t -> t.text())
                .collect(Collectors.joining("\n\n"));
        if (!StringUtils.hasText(analysis)) {
            log.error("Claude API response did not include text output. stopReason={}", response.stopReason().orElse(null));
            throw new BusinessException(HttpStatus.BAD_GATEWAY, "AI 분석 결과를 받지 못했습니다. 잠시 후 다시 시도해 주십시오.");
        }

        if (response.stopReason().filter(BetaStopReason.MAX_TOKENS::equals).isPresent()) {
            analysis += "\n\n(답변이 길어 일부만 보여 드립니다. 질문 범위를 좁혀 다시 요청해 주십시오.)";
        }
        log.info("AI analysis completed - model={} responseLength={}", response.model(), analysis.length());
        return analysis;
    }

    // 400~403 은 크레딧 소진(400)·키 폐기·권한 문제라 다시 시도해도 같다. 입력 길이·빈 값은 컨트롤러가 먼저 막는다.
    // 오류 메시지 문구로는 가르지 않는다(Anthropic 문서: 문구는 바뀔 수 있다).
    static String messageFor(int status) {
        return status >= 400 && status <= 403 ? SUSPENDED : FAILED;
    }
}
