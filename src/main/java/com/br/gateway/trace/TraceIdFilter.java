package com.br.gateway.trace;

import java.util.UUID;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;

import reactor.core.publisher.Mono;

/**
 * 요청마다 traceId를 새로 만든다. 밖에서 온 X-Trace-Id는 믿지 않고 덮어쓴다.
 * 서비스로 넘기는 요청 헤더, 앱에 돌려주는 응답 헤더, gateway 오류 응답 본문에 같은 값을 쓴다.
 * 라우트를 찾기 전에 돌아야 404 응답에도 traceId가 붙으므로 WebFilter로 맨 앞에 둔다.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class TraceIdFilter implements WebFilter {

    public static final String HEADER = "X-Trace-Id";
    private static final String ATTRIBUTE = TraceIdFilter.class.getName() + ".traceId";

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String traceId = UUID.randomUUID().toString().replace("-", "");
        exchange.getAttributes().put(ATTRIBUTE, traceId);

        ServerHttpRequest request = exchange.getRequest().mutate()
                .headers(headers -> headers.set(HEADER, traceId))
                .build();

        // 서비스가 응답에 X-Trace-Id를 실어 보내도 응답이 나가기 직전에 gateway 값으로 맞춘다.
        exchange.getResponse().beforeCommit(() -> {
            exchange.getResponse().getHeaders().set(HEADER, traceId);
            return Mono.empty();
        });

        return chain.filter(exchange.mutate().request(request).build());
    }

    public static String traceIdOf(ServerWebExchange exchange) {
        return exchange.getAttribute(ATTRIBUTE);
    }
}
