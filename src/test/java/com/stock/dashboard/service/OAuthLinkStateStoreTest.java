package com.stock.dashboard.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class OAuthLinkStateStoreTest {

    @Test
    @DisplayName("같은 사용자가 연동을 다시 시작하면 예전 state 는 지워지고, 다른 사용자의 state 는 남는다")
    void keepsOnlyLatestPerUser() {
        OAuthLinkStateStore store = new OAuthLinkStateStore();
        String first = store.issue("me@test.com", "kakao");
        String other = store.issue("you@test.com", "google");
        String second = store.issue("me@test.com", "google");

        assertThat(store.consume(first)).isNull();
        assertThat(store.consume(second).provider()).isEqualTo("google");
        assertThat(store.consume(second)).isNull();
        assertThat(store.consume(other).email()).isEqualTo("you@test.com");
    }
}
