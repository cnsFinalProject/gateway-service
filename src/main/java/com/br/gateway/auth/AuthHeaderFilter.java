package com.br.gateway.auth;

import java.util.List;
import java.util.Optional;

import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.support.ipresolver.RemoteAddressResolver;
import org.springframework.cloud.gateway.support.ipresolver.XForwardedRemoteAddressResolver;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;

import com.br.gateway.trace.AccessLogFilter;

import reactor.core.publisher.Mono;

/**
 * 서비스로 넘기기 직전에 앱이 보낸 사용자 헤더를 지우고, 확인한 토큰에서 꺼낸 값을 붙인다 (gateway 준비 문서 3장 헤더 표).
 * 서비스는 토큰을 다시 열지 않고 이 헤더를 믿는다. X-Device-Id는 앱이 보낸 값 그대로 넘긴다.
 * X-Client-Ip는 토큰이 없는 요청에도 언제나 gateway가 확인한 IP로 바꿔 넘긴다. IP는 로그에 남기지 않는다.
 */
@Component
public class AuthHeaderFilter implements GlobalFilter, Ordered {

    static final List<String> FROM_TOKEN = List.of("X-User-Id", "X-User-Role", "X-Session-Id", "X-Signup-Id");
    private static final String CLIENT_IP = "X-Client-Ip";

    // ALB가 X-Forwarded-For 맨 끝에 붙인 값만 믿는다. 앱이 앞에 적어 보낸 값은 무시한다.
    private static final RemoteAddressResolver IP_RESOLVER = XForwardedRemoteAddressResolver.maxTrustedIndex(1);

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        return exchange.getPrincipal()
                .doOnNext(principal -> AccessLogFilter.recordUser(exchange, principal))
                .filter(JwtAuthenticationToken.class::isInstance)
                .map(principal -> Optional.of(((JwtAuthenticationToken) principal).getToken()))
                .defaultIfEmpty(Optional.empty())
                .flatMap(jwt -> chain.filter(exchange.mutate()
                        .request(request -> request.headers(headers -> {
                            FROM_TOKEN.forEach(headers::remove);
                            headers.set(CLIENT_IP, clientIp(exchange)); // 앱이 보낸 값은 덮어써서 없앤다
                            jwt.ifPresent(token -> put(headers, token));
                            // Connection에 적힌 이름의 헤더는 라우팅 직전에 지워진다. 앱이 위 헤더를 지우지 못하게 웹소켓용 Upgrade만 남긴다
                            headers.setConnection(headers.getConnection().stream().filter("upgrade"::equalsIgnoreCase).toList());
                        }))
                        .build()));
    }

    /** gateway가 확인한 앱의 IP. X-Forwarded-For가 없으면 접속한 주소다. */
    public static String clientIp(ServerWebExchange exchange) {
        return IP_RESOLVER.resolve(exchange).getAddress().getHostAddress();
    }

    /** typ은 네 가지 중 하나이고 sub는 비어 있지 않다(SecurityConfig.tokenManager가 먼저 막는다). */
    private static void put(HttpHeaders headers, Jwt token) {
        String typ = token.getClaimAsString("typ");
        if ("SIGNUP".equals(typ)) {
            headers.set("X-Signup-Id", token.getSubject());
            return;
        }
        headers.set("X-User-Id", token.getSubject());
        headers.set("X-User-Role", "ADMIN".equals(typ) ? "ADMIN" : "USER");
        String sid = token.getClaimAsString("sid");
        if (sid != null) {
            headers.set("X-Session-Id", sid);
        }
    }

    @Override
    public int getOrder() {
        return 0;
    }
}
