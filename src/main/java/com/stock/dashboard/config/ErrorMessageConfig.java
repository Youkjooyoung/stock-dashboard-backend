package com.stock.dashboard.config;

import java.util.Map;

import org.springframework.boot.web.error.ErrorAttributeOptions;
import org.springframework.boot.webmvc.error.DefaultErrorAttributes;
import org.springframework.boot.webmvc.error.ErrorAttributes;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

/**
 * 컨트롤러 밖에서 난 오류(없는 주소, 지원하지 않는 방식·형식, 업로드 용량 초과, 필터 오류)는 Spring Boot 의 /error 로 간다.
 * GlobalExceptionHandler 는 Actuator 예외를 가리지 않으려고 controller 패키지에만 걸려 있어, 그 응답에는 message 가 없었다.
 * /error 응답에도 상태별 문구(message)를 넣는다. 예외 내용은 넣지 않는다.
 */
@Configuration
public class ErrorMessageConfig {

    @Bean
    public ErrorAttributes errorAttributes() {
        return new DefaultErrorAttributes() {
            @Override
            public Map<String, Object> getErrorAttributes(WebRequest request, ErrorAttributeOptions options) {
                Map<String, Object> attrs = super.getErrorAttributes(request, options);
                int status = attrs.get("status") instanceof Integer code ? code : 500;
                attrs.put("message", GlobalExceptionHandler.messageFor(HttpStatusCode.valueOf(status)));
                return attrs;
            }
        };
    }

    /**
     * 업로드 용량 초과는 컨트롤러를 고르기 전(multipart 해석 중)에 나서 GlobalExceptionHandler 범위 밖이다.
     * /error 로 넘기면 거기서 multipart 를 다시 해석하다 같은 오류가 나 본문이 비었으므로, 이 예외만 모든 요청에서 바로 응답한다.
     */
    @RestControllerAdvice
    static class UploadLimitHandler {
        @ExceptionHandler(MaxUploadSizeExceededException.class)
        ResponseEntity<Map<String, String>> tooLarge() {
            return ResponseEntity.status(HttpStatus.CONTENT_TOO_LARGE)
                    .body(Map.of("message", GlobalExceptionHandler.messageFor(HttpStatus.CONTENT_TOO_LARGE)));
        }
    }
}
