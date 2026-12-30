package com.br.gateway.trace;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatusCode;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;

import reactor.core.publisher.Mono;
import reactor.core.publisher.SignalType;

/**
 * 요청마다 한 줄을 남긴다: 메서드, 경로, 상태, 걸린 시간, traceId, userId (gateway 준비 문서 6장, INF-06).
 * 토큰 거절, 권한 거절, 요청 수 제한, 없는 주소처럼 gateway가 막은 요청도 남긴다(관리자 주소의 거절 기록은 여기에만 남는다).
 * Authorization 헤더, 본문, 쿼리 값은 남기지 않고(NFR-16), 경로에 든 아이디와 QR 값은 가린다.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class AccessLogFilter implements WebFilter {

    private static final Logger log = LoggerFactory.getLogger("access");
    private static final String USER_ID = AccessLogFilter.class.getName() + ".userId";

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String path = exchange.getRequest().getPath().value();
        if ("/actuator/health".equals(path)) {
            // 들아온 요청이 헬스체크면... 헬스체크 요청 자체가 들어오면 로그 도배를 막기 위해 로깅을 생략
            return chain.filter(exchange);
        }
        long start = System.nanoTime();
        AtomicBoolean logged = new AtomicBoolean(false);
        Consumer<Boolean> writeLog = includeStatus -> {
            if (logged.compareAndSet(false, true)) {
                HttpStatusCode status = includeStatus ? exchange.getResponse().getStatusCode() : null;
                log.info("{} {} {} {}ms traceId={} userId={}",
                        exchange.getRequest().getMethod().name(), safePath(path),
                        status == null ? "-" : status.value(), (System.nanoTime() - start) / 1_000_000,
                        TraceIdFilter.traceIdOf(exchange), exchange.getAttributeOrDefault(USER_ID, "-"));
            }
        };
        // GatewayExceptionHandler(404/503/500)는 WebFilter 체인 바깥에서 상태 코드를 세팅하므로
        // 응답 커밋 직전(beforeCommit)에 기록해야 예외 응답의 실제 상태 코드가 남는다.
        exchange.getResponse().beforeCommit(() -> {
            writeLog.accept(true);
            return Mono.empty();
        });
        // 커밋 전 클라이언트 취소 등 beforeCommit을 타지 않는 종료를 보완한다.
        // ON_ERROR는 바깥의 GatewayExceptionHandler가 응답을 쓰며 beforeCommit을 호출하므로 여기서는 건너뛴다.
        // CANCEL은 응답 커밋 전 종료이므로 기본 200 오표기를 막기 위해 상태를 "-"로 남긴다.
        return chain.filter(exchange).doFinally(signal -> {
            if (signal != SignalType.ON_ERROR) {
                writeLog.accept(signal != SignalType.CANCEL);
            }
        });
    }

    /** 토큰을 확인한 곳(헤더 붙이기, 권한 거절)에서 부른다. 가입 요청 토큰은 회원 번호가 없어 남기지 않는다. */
    public static void recordUser(ServerWebExchange exchange, Object principal) {
        if (principal instanceof JwtAuthenticationToken token
                && !"SIGNUP".equals(token.getToken().getClaimAsString("typ"))) {
            exchange.getAttributes().put(USER_ID, token.getName());
        }
    }

    /** 경로에 든 아이디(아이디 확인)와 QR 값(QR 스캔)을 가린다. */
    public static String safePath(String path) {
        return path.replaceFirst("^/api/v1/auth/login-ids/[^/]+", "/api/v1/auth/login-ids/*")
                .replaceFirst("^/api/v1/join/(?!invitee$)[^/]+$", "/api/v1/join/*");
    }
}
