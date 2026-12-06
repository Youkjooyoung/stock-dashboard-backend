package com.stock.dashboard.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 컨트롤러 밖에서 난 오류는 서블릿 컨테이너가 /error 로 다시 보낸다. MockMvc 는 이 단계를 거치지 않아 실제 서버를 띄워 확인한다.
 * 업로드 한도는 운영 설정(application-prod.properties)과 같게 둔다.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.servlet.multipart.max-file-size=5MB",
        "spring.servlet.multipart.max-request-size=20MB" })
@DisplayName("컨트롤러 밖 오류(404·405·413·415)도 {\"message\"} 로 이유를 준다")
class ErrorResponseServerTest {

    @LocalServerPort private int port;

    private final HttpClient http = HttpClient.newHttpClient();

    private String message(HttpResponse<String> res) throws Exception {
        return new ObjectMapper().readTree(res.body()).path("message").asText();
    }

    private HttpResponse<String> send(HttpRequest.Builder req) throws Exception {
        return http.send(req.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest.Builder to(String path) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
    }

    @Test
    void notFound() throws Exception {
        HttpResponse<String> res = send(to("/api/news/a/b").GET());
        assertThat(res.statusCode()).isEqualTo(404);
        assertThat(message(res)).isEqualTo("요청한 주소를 찾을 수 없습니다.");
    }

    @Test
    void methodNotAllowed() throws Exception {
        HttpResponse<String> res = send(to("/api/auth/login").DELETE());
        assertThat(res.statusCode()).isEqualTo(405);
        assertThat(message(res)).isEqualTo("지원하지 않는 요청 방식입니다.");
    }

    @Test
    void unsupportedMediaType() throws Exception {
        HttpResponse<String> res = send(to("/api/auth/login").header("Content-Type", "text/plain")
                .POST(HttpRequest.BodyPublishers.ofString("x")));
        assertThat(res.statusCode()).isEqualTo(415);
        assertThat(message(res)).isEqualTo("지원하지 않는 형식입니다.");
    }

    @Test
    void uploadTooLarge() throws Exception {
        String boundary = "b0undary";
        byte[] head = ("--" + boundary + "\r\nContent-Disposition: form-data; name=\"images\"; filename=\"a.png\"\r\n"
                + "Content-Type: image/png\r\n\r\n").getBytes(StandardCharsets.UTF_8);
        byte[] tail = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8);
        byte[] body = new byte[head.length + 5_500_000 + tail.length];   // 파일 하나 5.5MB (한도 5MB)
        System.arraycopy(head, 0, body, 0, head.length);
        System.arraycopy(tail, 0, body, body.length - tail.length, tail.length);

        HttpResponse<String> res = send(to("/api/auth/login").header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body)));
        assertThat(res.statusCode()).isEqualTo(413);
        assertThat(message(res)).isEqualTo("파일은 5MB, 한 번에 20MB까지 올릴 수 있습니다.");
    }
}
