package com.br.gateway.error;

import java.net.ConnectException;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeoutException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebExceptionHandler;

import com.br.common.error.CommonErrorCode;
import com.br.common.error.ErrorCode;
import com.br.common.error.ErrorResponse;
import com.br.gateway.trace.AccessLogFilter;
import com.br.gateway.trace.TraceIdFilter;

import reactor.core.publisher.Mono;
import reactor.netty.http.client.PrematureCloseException;
import tools.jackson.databind.json.JsonMapper;

/**
 * gateway 안에서 생긴 오류를 명세의 Error 모양 {code, message, fieldErrors, details, traceId}로 바꾼다.
 * 서비스가 돌려준 4xx, 5xx 응답은 여기로 오지 않고 그대로 앱에 간다.
 * Spring Boot 기본 처리기(-1)보다 먼저 돌도록 -2에 둔다.
 */
@Component
@Order(-2)
public class GatewayExceptionHandler implements WebExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GatewayExceptionHandler.class);
    // write가 static이라(SecurityConfig, 요청 수 제한 필터가 부름) 빈 대신 기본 설정 매퍼를 둔다.
    private static final JsonMapper JSON = JsonMapper.builder().build();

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
        return write(exchange, code, Map.of());
    }

    /** details 예: Map.of("nextStep", "ACCOUNT") */
    public static Mono<Void> write(ServerWebExchange exchange, ErrorCode code, Map<String, Object> details) {
        ServerHttpResponse response = exchange.getResponse();
        byte[] body = JSON.writeValueAsBytes(new ErrorResponse(
                code.name(), code.message(), List.of(), details, TraceIdFilter.traceIdOf(exchange)));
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
            return switch (rse.getStatusCode().value()) {
                // 라우트가 없거나 그 메서드가 없음. 명세에 없는 메서드와 경로의 조합은 모두 404로 답한다.
                case 404, 405 -> CommonErrorCode.NOT_FOUND;
                // 응답 제한 시간 초과(gateway가 504로 바꿔 던짐)와 서비스 사용 불가
                case 503, 504 -> CommonErrorCode.UPSTREAM_UNAVAILABLE;
                case 400 -> CommonErrorCode.VALIDATION_FAILED;
                default -> CommonErrorCode.INTERNAL_ERROR;
            };
        }
        return CommonErrorCode.INTERNAL_ERROR;
    }

    /** 서비스나 Valkey(세션 확인)에 연결하지 못했거나, 주소를 못 찾았거나, 제시간에 답을 못 받았거나, 답 중간에 끊겼다. */
    private static boolean isUpstreamFailure(Throwable ex) {
        for (Throwable t = ex; t != null; t = t.getCause()) {
            if (t instanceof DataAccessResourceFailureException
                    || t instanceof QueryTimeoutException
                    || t instanceof ConnectException
                    || t instanceof UnknownHostException
                    || t instanceof TimeoutException
                    || t instanceof PrematureCloseException) {
                return true;
            }
        }
        return false;
    }
}


/**
 * [1] Netty + ReactorHttpHandlerAdapter          (MVC의 Tomcat)
 *  │
 *  ▼
 * [2] HttpWebHandlerAdapter                      (ServerWebExchange 생성)
 *  │
 *  ▼
 * [3] ExceptionHandlingWebHandler                (WebExceptionHandler 모음 — 최외곽 try-catch)
 *  │   ├─ @Order(-2) GatewayExceptionHandler
 *  │   ├─ @Order(-1) DefaultErrorWebExceptionHandler
 *  │   └─ @Order(0)  ResponseStatusExceptionHandler
 *  │
 *  ▼
 * [4] FilteringWebHandler                        (WebFilter 체인 — MVC의 Servlet Filter 체인)
 *  │   ├─ HIGHEST_PRECEDENCE     TraceIdFilter
 *  │   ├─ HIGHEST_PRECEDENCE + 1 AccessLogFilter
 *  │   ├─ -100                   SecurityWebFilterChain (Spring Security)
 *  │   └─ ... (기타 기본 WebFilter)
 *  │
 *  ▼
 * [5] DispatcherHandler                          (MVC의 DispatcherServlet)
 *  │   ├─ HandlerMapping       (누가 처리할지 찾기)
 *  │   ├─ HandlerAdapter       (찾은 핸들러 실행)
 *  │   └─ HandlerResultHandler (결과를 응답으로 쓰기)
 *  │
 *  ▼
 * [6] 실제 핸들러 (여기서 일반 WebFlux vs Gateway가 갈림!)
 *      ├─ (일반 WebFlux라면) @RestController + @RestControllerAdvice
 *      └─ (이 프로젝트 Gateway)
 *          RoutePredicateHandlerMapping (application.yaml 라우트 찾기)
 *            └─ Gateway FilteringWebHandler (GlobalFilter + GatewayFilter 체인)
 *                ├─ NettyWriteResponseFilter (-1, 응답을 클라이언트에 돌려보냄)
 *                ├─ AuthHeaderFilter (0, 토큰에서 X-User-Id 등 헤더 주입)
 *                ├─ RateLimitGatewayFilterFactory (라우트별 429 제한)
 *                └─ NettyRoutingFilter (맨 안쪽, 실제 뒷단 서비스로 HTTP 요청 발사!)
 *
 *
 */