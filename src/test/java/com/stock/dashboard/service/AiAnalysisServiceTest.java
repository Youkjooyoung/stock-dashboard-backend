package com.stock.dashboard.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import com.stock.dashboard.exception.BusinessException;

@DisplayName("AI 분석 오류 안내")
class AiAnalysisServiceTest {

    @Test
    @DisplayName("크레딧 소진(400)·키·권한 오류는 중단 안내, 일시 오류는 재시도 안내")
    void messageByStatus() {
        assertThat(AiAnalysisService.messageFor(400)).isEqualTo(AiAnalysisService.SUSPENDED);
        assertThat(AiAnalysisService.messageFor(401)).isEqualTo(AiAnalysisService.SUSPENDED);
        assertThat(AiAnalysisService.messageFor(402)).isEqualTo(AiAnalysisService.SUSPENDED);
        assertThat(AiAnalysisService.messageFor(403)).isEqualTo(AiAnalysisService.SUSPENDED);
        assertThat(AiAnalysisService.messageFor(429)).contains("잠시 후 다시 시도");
        assertThat(AiAnalysisService.messageFor(529)).contains("잠시 후 다시 시도");
    }

    @Test
    @DisplayName("키가 없으면 503 중단 안내(사용 횟수는 컨트롤러가 돌려준다)")
    void noKeyIsSuspended() {
        AiAnalysisService service = new AiAnalysisService("", "claude-opus-5-5");
        assertThatThrownBy(() -> service.analyze("분석", null))
                .isInstanceOf(BusinessException.class)
                .hasMessage(AiAnalysisService.SUSPENDED)
                .extracting(e -> ((BusinessException) e).getStatus())
                .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    }
}
