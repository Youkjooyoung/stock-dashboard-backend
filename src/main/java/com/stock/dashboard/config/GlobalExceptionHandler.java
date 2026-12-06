package com.stock.dashboard.config;

import java.util.Map;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

import com.stock.dashboard.exception.BusinessException;

import lombok.extern.slf4j.Slf4j;

/** 컨트롤러 예외를 {"message": ...} 응답으로 바꾼다. BusinessException 등 사용자용 메시지만 그대로 보내고, 그 밖의 예외는 고정 문구로 감춘다. */
@Slf4j
@RestControllerAdvice(basePackages = "com.stock.dashboard.controller")
public class GlobalExceptionHandler {

    private static final String SERVER_ERROR_MESSAGE = "서버에 문제가 생겼습니다. 잠시 후 다시 시도해 주십시오.";

    /**
     * 상태 코드별 기본 문구. 컨트롤러 밖의 오류(/error, 인증·권한 거부)도 같은 문구를 쓴다.
     * 413 은 application-prod.properties 의 spring.servlet.multipart.max-file-size·max-request-size 와 맞춘다.
     */
    public static String messageFor(HttpStatusCode status) {
        return switch (status.value()) {
            case 400 -> "요청 형식이 올바르지 않습니다.";
            case 401 -> "로그인이 필요합니다.";
            case 403 -> "이 기능을 쓸 권한이 없습니다.";
            case 404 -> "요청한 주소를 찾을 수 없습니다.";
            case 405 -> "지원하지 않는 요청 방식입니다.";
            case 413 -> "파일은 5MB, 한 번에 20MB까지 올릴 수 있습니다.";
            case 415 -> "지원하지 않는 형식입니다.";
            case 429 -> "요청이 너무 많습니다. 잠시 후 다시 시도해 주십시오.";
            default  -> status.is5xxServerError() ? SERVER_ERROR_MESSAGE : "요청을 처리할 수 없습니다.";
        };
    }

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<Map<String, String>> handleBusiness(BusinessException e) {
        log.warn("[경고] 처리된 예외: {}", e.getMessage());
        return message(e.getStatus(), e.getMessage());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> handleIllegalArgument(IllegalArgumentException e) {
        // 라이브러리가 던진 IllegalArgumentException 의 메시지(내부 정보)가 나가지 않게 고정 문구로 응답한다.
        // 사용자에게 보여줄 메시지는 BusinessException 으로 던진다.
        log.warn("[경고] 잘못된 인자: {}", e.getMessage());
        return message(HttpStatus.BAD_REQUEST, "요청 값이 올바르지 않습니다.");
    }

    // 중복 키 등 DB 제약 위반: SQL 문장이 응답에 섞이지 않도록 고정 문구로 응답한다.
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<Map<String, String>> handleDataIntegrity(DataIntegrityViolationException e) {
        // 원문 메시지에는 중복된 값(이메일 등)이 들어 있어 남기지 않는다.
        log.warn("[경고] DB 제약 위반: {}", e.getMostSpecificCause().getClass().getSimpleName());
        return message(HttpStatus.CONFLICT, "이미 사용 중이거나 쓸 수 없는 값입니다.");
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<Map<String, String>> handleMissingParameter(MissingServletRequestParameterException e) {
        return message(HttpStatus.BAD_REQUEST, "필요한 값이 빠졌습니다.");
    }

    @ExceptionHandler({
        MissingServletRequestPartException.class,
        MethodArgumentTypeMismatchException.class,
        HttpMessageNotReadableException.class
    })
    public ResponseEntity<Map<String, String>> handleBadRequest(Exception e) {
        return message(HttpStatus.BAD_REQUEST, "요청 형식이 올바르지 않습니다.");
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, String>> handleGeneral(Exception e) {
        // 405, 413, 415 같은 Spring MVC 예외는 원래 상태 코드를 유지한다.
        if (e instanceof ErrorResponse errorResponse) {
            return message(errorResponse.getStatusCode(), messageFor(errorResponse.getStatusCode()));
        }
        log.error("[오류] 처리되지 않은 예외: {}", e.getMessage(), e);
        return message(HttpStatus.INTERNAL_SERVER_ERROR, SERVER_ERROR_MESSAGE);
    }

    private ResponseEntity<Map<String, String>> message(HttpStatusCode status, String message) {
        return ResponseEntity.status(status).body(Map.of("message", message != null ? message : SERVER_ERROR_MESSAGE));
    }
}
