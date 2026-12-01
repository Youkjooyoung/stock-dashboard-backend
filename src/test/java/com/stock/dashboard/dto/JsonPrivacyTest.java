package com.stock.dashboard.dto;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.json.JsonMapper;

/**
 * [보안] Spring Boot 4 는 응답 JSON 을 Jackson 3 로 만든다.
 * 채팅·알림 응답에서 이메일을 숨기는 @JsonIgnore(Jackson 2 패키지 어노테이션)가 Jackson 3 에서도 적용되는지 확인한다.
 */
@DisplayName("[보안] Jackson 3 응답에서 이메일이 빠진다")
class JsonPrivacyTest {

    private final JsonMapper mapper = JsonMapper.builder().build();

    @Test
    @DisplayName("채팅 메시지 JSON 에는 공개 ID(senderId)만 있고 이메일·내부 ITEM_ID 는 없다")
    void chatMessageHidesEmail() {
        ChatMessageDto msg = new ChatMessageDto();
        msg.setItemId(9);
        msg.setSenderId(7);
        msg.setContent("안녕");

        String json = mapper.writeValueAsString(msg);

        assertThat(json).doesNotContain("email").doesNotContain("itemId").contains("\"senderId\":7");
    }

    @Test
    @DisplayName("알림 JSON 에 사용자 이메일이 없다")
    void priceAlertHidesEmail() {
        PriceAlertDto alert = new PriceAlertDto();
        alert.setUserEmail("secret@test.com");
        alert.setTicker("005930");

        assertThat(mapper.writeValueAsString(alert)).doesNotContain("secret@test.com");
    }
}
