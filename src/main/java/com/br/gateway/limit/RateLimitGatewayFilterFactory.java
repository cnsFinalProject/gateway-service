package com.br.gateway.limit;

import java.net.InetSocketAddress;
import java.security.Principal;
import java.time.Clock;
import java.time.Duration;
import java.util.List;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cloud.gateway.filter.GatewayFilter;
import org.springframework.cloud.gateway.filter.factory.AbstractGatewayFilterFactory;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.cloud.gateway.support.ipresolver.RemoteAddressResolver;
import org.springframework.cloud.gateway.support.ipresolver.XForwardedRemoteAddressResolver;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ServerWebExchange;

import com.br.common.error.CommonErrorCode;
import com.br.gateway.error.GatewayExceptionHandler;

import reactor.core.publisher.Mono;

/**
 * 라우트 하나에서 1분에 받는 요청 수를 IP나 회원마다 센다 (gateway 준비 문서 6장). 넘으면 429 RATE_LIMITED.
 * 라우트에 {@code RateLimit=ip,10} 또는 {@code RateLimit=user,20}으로 붙인다. 회원 토큰이 없으면 IP로 센다.
 * 세는 곳은 Valkey라 gateway 파드가 여러 개여도 같이 센다.
 * Valkey가 답하지 않으면 세지 않고 통과시킨다. 약관, 아이디 확인 같은 공개 주소가 Valkey 때문에 멈추지 않게 하려는 것이고,
 * 회원 주소는 세션 확인(SessionCheck)이 Valkey 장애 때 503으로 막는다.
 */
@Component
public class RateLimitGatewayFilterFactory extends AbstractGatewayFilterFactory<RateLimitGatewayFilterFactory.Config> {

    private static final Logger log = LoggerFactory.getLogger(RateLimitGatewayFilterFactory.class);

    private static final Duration WINDOW = Duration.ofMinutes(1);
    private static final String WINDOW_SECONDS = String.valueOf(WINDOW.toSeconds());

    // INCR과 EXPIRE를 단일 Lua 스크립트로 원자 실행해 연결 끊김 시 TTL 없는 키 잔류를 막는다.
    private static final DefaultRedisScript<Long> INCREMENT_WITH_TTL = new DefaultRedisScript<>(
            """
            local n = redis.call('INCR', KEYS[1])
            if n == 1 or redis.call('TTL', KEYS[1]) < 0 then
              redis.call('EXPIRE', KEYS[1], tonumber(ARGV[1]))
            end
            return n
            """,
            Long.class);

    // ALB가 X-Forwarded-For 맨 끝에 붙인 값만 믿는다. 앱이 앞에 적어 보낸 값은 무시한다.
    private static final RemoteAddressResolver CLIENT_IP = XForwardedRemoteAddressResolver.maxTrustedIndex(1);

    private final ReactiveStringRedisTemplate valkey;
    private final Clock clock;

    @Autowired
    public RateLimitGatewayFilterFactory(ReactiveStringRedisTemplate valkey, @Nullable Clock clock) {
        super(Config.class);
        this.valkey = valkey;
        this.clock = clock != null ? clock : Clock.systemUTC();
    }

    @Override
    public List<String> shortcutFieldOrder() {
        return List.of("by", "perMinute");
    }

    @Override
    public GatewayFilter apply(Config config) {
        return (exchange, chain) -> {
            Route route = exchange.getRequiredAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
            Mono<String> user = "user".equals(config.by)
                    ? exchange.getPrincipal().map(Principal::getName).map(id -> "user:" + id)
                    : Mono.empty();
            return user
                    .switchIfEmpty(Mono.fromSupplier(() -> "ip:" + clientIp(exchange)))
                    .flatMap(who -> count("rate:" + route.getId() + ":" + who + ":" + clock.instant().getEpochSecond() / 60))
                    .flatMap(n -> n > config.perMinute
                            ? GatewayExceptionHandler.write(exchange, CommonErrorCode.RATE_LIMITED)
                            : chain.filter(exchange));
        };
    }

    static String clientIp(ServerWebExchange exchange) {
        String ip = host(CLIENT_IP.resolve(exchange));
        if (!StringUtils.hasText(ip)) {
            ip = host(exchange.getRequest().getRemoteAddress());
        }
        return StringUtils.hasText(ip) ? ip : "unknown";
    }

    private static @Nullable String host(@Nullable InetSocketAddress address) {
        if (address == null) {
            return null;
        }
        return address.getAddress() != null ? address.getAddress().getHostAddress() : address.getHostString();
    }

    // INCR과 TTL 설정을 원자적으로 처리한다. Valkey 장애 시 공개 주소 가용성을 위해 통과시킨다.
    private Mono<Long> count(String key) {
        return valkey.execute(INCREMENT_WITH_TTL, List.of(key), List.of(WINDOW_SECONDS))
                .next()
                .defaultIfEmpty(0L)
                .onErrorResume(DataAccessException.class, e -> {
                    log.warn("요청 수를 세지 못해 통과시킴 cause={}", e.toString());
                    return Mono.just(0L);
                });
    }

    public static class Config {
        /** ip 또는 user */
        private String by;
        private int perMinute;

        public String getBy() {
            return by;
        }

        public void setBy(String by) {
            this.by = by;
        }

        public int getPerMinute() {
            return perMinute;
        }

        public void setPerMinute(int perMinute) {
            this.perMinute = perMinute;
        }
    }
}
