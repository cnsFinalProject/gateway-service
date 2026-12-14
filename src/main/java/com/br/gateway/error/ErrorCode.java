package com.br.gateway.error;

import org.springframework.http.HttpStatus;

/**
 * gateway가 직접 만드는 오류. 코드와 HTTP 상태는 API 명세서 오류 코드 탭을 따른다.
 * NOT_FOUND는 명세 반영 전 가안이다 (gateway 준비 문서 정할 것 13).
 * 토큰과 세션 관련 코드(UNAUTHENTICATED 등)는 2단계에서 더한다.
 */
public enum ErrorCode {

    VALIDATION_FAILED(HttpStatus.BAD_REQUEST, "요청 형식이 올바르지 않아요."),
    NOT_FOUND(HttpStatus.NOT_FOUND, "요청한 기능을 찾을 수 없어요."),
    UPSTREAM_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "잠시 후 다시 시도해 주세요."),
    INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "일시적인 오류가 생겼어요. 잠시 후 다시 시도해 주세요.");

    private final HttpStatus status;
    private final String message;

    ErrorCode(HttpStatus status, String message) {
        this.status = status;
        this.message = message;
    }

    public HttpStatus status() {
        return status;
    }

    public String message() {
        return message;
    }
}
