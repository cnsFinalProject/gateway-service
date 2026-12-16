package com.br.gateway.error;

import java.net.ConnectException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeoutException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebExceptionHandler;

import com.br.common.error.CommonErrorCode;
import com.br.common.error.ErrorCode;
import com.br.gateway.trace.AccessLogFilter;
import com.br.gateway.trace.TraceIdFilter;

import reactor.core.publisher.Mono;
import reactor.netty.http.client.PrematureCloseException;

/**
 * gateway 안에서 생긴 오류를 명세의 Error 모양 {code, message, fieldErrors, details, traceId}로 바꾼다.
 * 서비스가 돌려준 4xx, 5xx 응답은 여기로 오지 않고 그대로 앱에 간다.
 * Spring Boot 기본 처리기(-1)보다 먼저 돌도록 -2에 둔다.
 */
@Component
@Order(-2)
public class GatewayExceptionHandler implements WebExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GatewayExceptionHandler.class);

    @Override
    public Mono<Void> handle(ServerWebExchange exchange, Throwable ex) {
        ServerHttpResponse response = exchange.getResponse();
        if (response.isCommitted()) {
            return Mono.error(ex);
        }

        ErrorCode code = classify(ex);
        String traceId = TraceIdFilter.traceIdOf(exchange);
        String method = exchange.getRequest().getMethod().name();
        String path = AccessLogFilter.safePath(exchange.getRequest().getPath().value());
        if (code == CommonErrorCode.INTERNAL_ERROR) {
            log.error("{} {} -> {} traceId={}", method, path, code, traceId, ex);
        } else {
            log.warn("{} {} -> {} traceId={} cause={}", method, path, code, traceId, ex.toString());
        }

        return write(exchange, code);
    }

    /** 오류 응답을 쓴다. 토큰과 접근 등급에서 막힌 응답(auth 패키지)도 이 모양을 쓴다. */
    public static Mono<Void> write(ServerWebExchange exchange, ErrorCode code) {
        return write(exchange, code, "{}");
    }

    /** details는 응답 본문에 그대로 넣는 JSON 객체다. 예: {"nextStep":"ACCOUNT"} */
    public static Mono<Void> write(ServerWebExchange exchange, ErrorCode code, String detailsJson) {
        ServerHttpResponse response = exchange.getResponse();
        byte[] body = toJson(code, detailsJson, TraceIdFilter.traceIdOf(exchange)).getBytes(StandardCharsets.UTF_8);
        response.setStatusCode(code.status());
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        response.getHeaders().setContentLength(body.length);
        return response.writeWith(Mono.just(response.bufferFactory().wrap(body)));
    }

    static ErrorCode classify(Throwable ex) {
        if (isUpstreamFailure(ex)) {
            return CommonErrorCode.UPSTREAM_UNAVAILABLE;
        }
        if (ex instanceof ResponseStatusException rse) {
            HttpStatusCode status = rse.getStatusCode();
            // 라우트가 없거나 그 메서드가 없음. 명세에 없는 메서드와 경로의 조합은 모두 404로 답한다.
            if (status.value() == HttpStatus.NOT_FOUND.value()
                    || status.value() == HttpStatus.METHOD_NOT_ALLOWED.value()) {
                return CommonErrorCode.NOT_FOUND;
            }
            // 응답 제한 시간 초과(gateway가 504로 바꿔 던짐)와 서비스 사용 불가
            if (status.value() == HttpStatus.GATEWAY_TIMEOUT.value()
                    || status.value() == HttpStatus.SERVICE_UNAVAILABLE.value()) {
                return CommonErrorCode.UPSTREAM_UNAVAILABLE;
            }
            if (status.value() == HttpStatus.BAD_REQUEST.value()) {
                return CommonErrorCode.VALIDATION_FAILED;
            }
        }
        return CommonErrorCode.INTERNAL_ERROR;
    }

    /** 서비스에 연결하지 못했거나, 주소를 못 찾았거나, 제시간에 답을 못 받았거나, 답 중간에 끊겼다. */
    private static boolean isUpstreamFailure(Throwable ex) {
        for (Throwable t = ex; t != null; t = t.getCause()) {
            // Valkey(세션 확인)에 닿지 못했거나 제시간에 답을 못 받음
            if (t instanceof DataAccessResourceFailureException
                    || t instanceof QueryTimeoutException
                    || t instanceof ConnectException
                    || t instanceof UnknownHostException
                    || t instanceof TimeoutException
                    || t instanceof PrematureCloseException) {
                return true;
            }
            if (t.getCause() == t) {
                break;
            }
        }
        return false;
    }

    private static String toJson(ErrorCode code, String detailsJson, String traceId) {
        return "{\"code\":\"" + escape(code.name())
                + "\",\"message\":\"" + escape(code.message())
                + "\",\"fieldErrors\":[],\"details\":" + detailsJson + ",\"traceId\":"
                + (traceId == null ? "null" : "\"" + escape(traceId) + "\"")
                + "}";
    }

    private static String escape(String value) {
        StringBuilder sb = new StringBuilder(value.length());
        for (char c : value.toCharArray()) {
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }
}
