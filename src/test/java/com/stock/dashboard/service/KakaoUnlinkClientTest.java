package com.stock.dashboard.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.Flow;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

@DisplayName("KakaoUnlinkClient: 카카오 연결 끊기")
class KakaoUnlinkClientTest {

    private final HttpClient httpClient = mock(HttpClient.class);
    private final KakaoUnlinkClient client = new KakaoUnlinkClient(httpClient);
    @SuppressWarnings("unchecked")
    private final HttpResponse<Void> response = mock(HttpResponse.class);

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() throws Exception {
        ReflectionTestUtils.setField(client, "adminKey", "test-admin-key");
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(response);
    }

    @Test
    @DisplayName("어드민 키 헤더와 회원번호를 폼으로 보낸다")
    @SuppressWarnings("unchecked")
    void sendsAdminKeyAndTargetId() throws Exception {
        when(response.statusCode()).thenReturn(200);

        assertThat(client.unlinkIfKakao("KAKAO", "4001")).isTrue();

        ArgumentCaptor<HttpRequest> req = ArgumentCaptor.forClass(HttpRequest.class);
        verify(httpClient).send(req.capture(), any(HttpResponse.BodyHandler.class));
        assertThat(req.getValue().uri().toString()).isEqualTo(KakaoUnlinkClient.UNLINK_URL);
        assertThat(req.getValue().method()).isEqualTo("POST");
        assertThat(req.getValue().headers().firstValue("Authorization")).hasValue("KakaoAK test-admin-key");
        assertThat(bodyOf(req.getValue())).isEqualTo("target_id_type=user_id&target_id=4001");
    }

    @Test
    @DisplayName("카카오가 오류를 주거나 연결이 끊겨도 예외 없이 false (우리 쪽 해제·파기는 계속된다)")
    @SuppressWarnings("unchecked")
    void failureIsSwallowed() throws Exception {
        when(response.statusCode()).thenReturn(500);
        assertThat(client.unlinkIfKakao("KAKAO", "4001")).isFalse();

        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenThrow(new IOException("down"));
        assertThat(client.unlinkIfKakao("KAKAO", "4001")).isFalse();
    }

    @Test
    @DisplayName("카카오가 아니거나 회원번호·어드민 키가 없으면 호출하지 않는다")
    void skipsWhenNotApplicable() {
        assertThat(client.unlinkIfKakao("GOOGLE", "g-1")).isFalse();
        assertThat(client.unlinkIfKakao("KAKAO", null)).isFalse();
        ReflectionTestUtils.setField(client, "adminKey", "");
        assertThat(client.unlinkIfKakao("KAKAO", "4001")).isFalse();
        verifyNoInteractions(httpClient);
    }

    private static String bodyOf(HttpRequest request) {
        HttpResponse.BodySubscriber<String> body = HttpResponse.BodySubscribers.ofString(StandardCharsets.UTF_8);
        request.bodyPublisher().orElseThrow().subscribe(new Flow.Subscriber<ByteBuffer>() {
            @Override public void onSubscribe(Flow.Subscription s) { body.onSubscribe(s); }
            @Override public void onNext(ByteBuffer item) { body.onNext(List.of(item)); }
            @Override public void onError(Throwable t) { body.onError(t); }
            @Override public void onComplete() { body.onComplete(); }
        });
        return body.getBody().toCompletableFuture().join();
    }
}
