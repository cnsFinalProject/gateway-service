package com.br.gateway.auth;

import static org.springframework.http.HttpMethod.GET;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.http.HttpMethod.PUT;

import java.security.interfaces.RSAPublicKey;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.ReactiveAuthenticationManager;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtValidationException;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtIssuerReactiveAuthenticationManagerResolver;
import org.springframework.security.oauth2.server.resource.authentication.JwtReactiveAuthenticationManager;
import org.springframework.security.oauth2.server.resource.web.server.authentication.ServerBearerTokenAuthenticationConverter;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.ServerAuthenticationEntryPoint;
import org.springframework.security.web.server.authorization.ServerAccessDeniedHandler;
import org.springframework.security.web.server.context.NoOpServerSecurityContextRepository;
import org.springframework.security.web.server.util.matcher.PathPatternParserServerWebExchangeMatcher;
import org.springframework.security.web.server.util.matcher.ServerWebExchangeMatcher;
import org.springframework.web.server.ServerWebExchange;

import com.br.common.error.CommonErrorCode;
import com.br.common.error.ErrorCode;
import com.br.gateway.error.GatewayExceptionHandler;
import com.br.gateway.trace.AccessLogFilter;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * 토큰 확인과 접근 등급 (gateway 준비 문서 3장). 등급 규칙의 원본은 이 파일이다.
 * 회원 등급이 기본이고, 그 밖의 등급인 주소만 아래 RULES에 적는다.
 * 라우팅 표(application.yaml)와 어긋나지 않는지는 SpecApiTest가 명세 API 전부를 토큰 종류별로 불러 확인한다.
 */
@Configuration
@EnableWebFluxSecurity
public class SecurityConfig {

    /** 접근 등급과 통과하는 토큰 종류(typ 클레임). 토큰 종류가 없으면 토큰 없이 통과한다. OPTIONAL은 토큰이 없어도 통과한다. */
    enum Access {
        PUBLIC,
        OPTIONAL("USER"),
        SIGNUP("SIGNUP"),
        ONBOARDING_ONLY("ONBOARDING"),
        ONBOARDING_OR_MEMBER("ONBOARDING", "USER"),
        MEMBER("USER"),
        ADMIN("ADMIN");

        final String[] tokens;

        Access(String... tokens) {
            this.tokens = tokens;
        }
    }

    /** 회원 등급이 아닌 주소. 먼저 적은 등급이 먼저 맞춰진다(관리자 로그인과 토큰 재발급은 PUBLIC이 ADMIN보다 앞). */
    static final Map<Access, List<ServerWebExchangeMatcher>> RULES = new EnumMap<>(Access.class);

    static {
        rule(Access.PUBLIC, GET,
                "/api/v1/auth/login-ids/{loginId}/availability",
                "/api/v1/terms",
                "/api/v1/openbanking/callback",
                "/actuator/health",
                "/health/*");
        rule(Access.PUBLIC, POST,
                "/api/v1/auth/signup",
                "/api/v1/auth/login",
                "/api/v1/auth/token/refresh",
                "/api/v1/auth/kakao/login",
                "/api/v1/auth/find-login-id",
                "/api/v1/auth/password/reset",
                "/api/v1/admin/auth/login",
                "/api/v1/admin/auth/token/refresh");
        rule(Access.OPTIONAL, POST, "/api/v1/auth/identity-verifications");
        rule(Access.SIGNUP, PUT, "/api/v1/me/terms-agreements");
        rule(Access.SIGNUP, POST, "/api/v1/me/identity");
        rule(Access.ONBOARDING_ONLY, PUT, "/api/v1/me/pin");
        rule(Access.ONBOARDING_OR_MEMBER, GET, "/api/v1/me", "/api/v1/me/accounts/candidates");
        rule(Access.ONBOARDING_OR_MEMBER, POST, "/api/v1/auth/logout", "/api/v1/openbanking/registrations");
        rule(Access.ADMIN, null, "/api/v1/admin/**");
    }

    private static final Set<String> SESSION_TOKENS = Set.of("ONBOARDING", "USER", "ADMIN");

    /**
     * 토큰의 iss로 확인할 공개 키를 고른다. iss는 서명을 확인하기 전에 읽지만 키를 고르는 데만 쓰므로, 꾸며 써도 서명에서 걸린다.
     * 서비스마다 낼 수 있는 typ을 묶어 두어 user 키로 만든 ADMIN 토큰은 통과하지 못한다. iss가 없거나 모르는 값이면 401이다.
     */
    @Bean
    JwtIssuerReactiveAuthenticationManagerResolver tokenManagers(
            @Value("${JWT_USER_PUBLIC_KEY_LOCATION}") RSAPublicKey userKey,
            @Value("${JWT_ADMIN_PUBLIC_KEY_LOCATION}") RSAPublicKey adminKey,
            SessionCheck sessions) {
        Map<String, ReactiveAuthenticationManager> managers = Map.of(
                "baroborrow-user", tokenManager(userKey, Set.of("SIGNUP", "ONBOARDING", "USER"), sessions),
                "baroborrow-admin", tokenManager(adminKey, Set.of("ADMIN"), sessions));
        return new JwtIssuerReactiveAuthenticationManagerResolver(issuer -> Mono.justOrEmpty(managers.get(issuer)));
    }

    /** 서명(RS256), 만료, 필수 클레임이 맞으면 세션을 확인하고 typ을 권한으로 바꾼다. */
    private static ReactiveAuthenticationManager tokenManager(RSAPublicKey key, Set<String> types, SessionCheck sessions) {
        NimbusReactiveJwtDecoder decoder = NimbusReactiveJwtDecoder.withPublicKey(key).build();
        // Spring은 exp가 아예 없는 토큰을 통과시키므로 여기서 막는다.
        decoder.setJwtValidator(JwtValidators.createDefaultWithValidators(List.of(
                new JwtClaimValidator<Object>(JwtClaimNames.EXP, Objects::nonNull),
                new JwtClaimValidator<Object>(JwtClaimNames.SUB, sub -> sub instanceof String s && !s.isBlank()),
                new JwtClaimValidator<Object>("typ", typ -> typ instanceof String s && types.contains(s)))));

        JwtGrantedAuthoritiesConverter typ = new JwtGrantedAuthoritiesConverter();
        typ.setAuthoritiesClaimName("typ");
        typ.setAuthorityPrefix("");
        JwtAuthenticationConverter jwtConverter = new JwtAuthenticationConverter();
        jwtConverter.setJwtGrantedAuthoritiesConverter(typ);

        JwtReactiveAuthenticationManager manager = new JwtReactiveAuthenticationManager(decoder);
        manager.setJwtAuthenticationConverter(token -> sessions.verify(token)
                .then(Mono.fromSupplier(() -> jwtConverter.convert(token))));
        return manager;
    }

    @Bean
    SecurityWebFilterChain securityWebFilterChain(ServerHttpSecurity http,
            JwtIssuerReactiveAuthenticationManagerResolver tokenManagers) {
        ServerAuthenticationEntryPoint unauthenticated = (exchange, e) -> GatewayExceptionHandler.write(exchange,
                e instanceof SessionCheck.SessionReplacedException ? CommonErrorCode.SESSION_REPLACED
                        : isExpired(e) ? CommonErrorCode.TOKEN_EXPIRED
                        : CommonErrorCode.UNAUTHENTICATED);
        ServerAccessDeniedHandler denied = (exchange, e) -> exchange.getPrincipal()
                .doOnNext(principal -> AccessLogFilter.recordUser(exchange, principal))
                .map(principal -> typOf((Authentication) principal))
                .defaultIfEmpty("")
                .zipWith(accessOf(exchange))
                .flatMap(t -> {
                    ErrorCode code = deniedCode(t.getT1(), t.getT2());
                    // gateway에서는 가입 전용 토큰이 회원 주소에 왔을 때만 나므로 남은 단계는 늘 ACCOUNT다.
                    Map<String, Object> details = code == CommonErrorCode.ONBOARDING_INCOMPLETE
                            ? Map.of("nextStep", "ACCOUNT") : Map.of();
                    return GatewayExceptionHandler.write(exchange, code, details);
                });

        // 공개 주소에는 앱이 만료된 토큰을 실어 보내도 확인하지 않는다(로그인, 토큰 재발급).
        ServerBearerTokenAuthenticationConverter bearer = new ServerBearerTokenAuthenticationConverter();

        return http
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                // 관리자 웹의 사전 요청(OPTIONS)을 토큰 확인 전에 답한다. 허용 주소는 CorsConfig
                .cors(Customizer.withDefaults())
                .httpBasic(ServerHttpSecurity.HttpBasicSpec::disable)
                .formLogin(ServerHttpSecurity.FormLoginSpec::disable)
                .logout(ServerHttpSecurity.LogoutSpec::disable)
                .securityContextRepository(NoOpServerSecurityContextRepository.getInstance())
                .authorizeExchange(auth -> {
                    RULES.forEach((access, matchers) -> {
                        var spec = auth.matchers(matchers.toArray(ServerWebExchangeMatcher[]::new));
                        if (access.tokens.length == 0) {
                            spec.permitAll();
                        } else if (access == Access.OPTIONAL) {
                            // 토큰이 없으면 통과하고, 실었으면 그 종류여야 한다.
                            spec.access((authentication, context) -> authentication
                                    .map(a -> !(a instanceof JwtAuthenticationToken)
                                            || List.of(access.tokens).contains(typOf(a)))
                                    .defaultIfEmpty(true)
                                    .map(AuthorizationDecision::new));
                        } else {
                            spec.hasAnyAuthority(access.tokens);
                        }
                    });
                    auth.anyExchange().hasAnyAuthority(Access.MEMBER.tokens);
                })
                .oauth2ResourceServer(rs -> rs
                        .bearerTokenConverter(exchange -> matches(exchange, Access.PUBLIC)
                                .flatMap(isPublic -> isPublic ? Mono.empty() : bearer.convert(exchange)))
                        .authenticationManagerResolver(tokenManagers)
                        .authenticationEntryPoint(unauthenticated)
                        .accessDeniedHandler(denied))
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint(unauthenticated)
                        .accessDeniedHandler(denied))
                .build();
    }

    /** 토큰은 맞지만 이 등급에 맞지 않을 때의 오류 (gateway 준비 문서 3장 "등급에 맞지 않을 때"). */
    static ErrorCode deniedCode(String typ, Access access) {
        if (access == Access.ADMIN) {
            return CommonErrorCode.FORBIDDEN;
        }
        // 가입 요청 토큰은 로그인한 것이 아니다. typ이 없는 토큰도 같게 본다.
        if (!SESSION_TOKENS.contains(typ)) {
            return CommonErrorCode.UNAUTHENTICATED;
        }
        if (typ.equals("ONBOARDING") && access == Access.MEMBER) {
            return CommonErrorCode.ONBOARDING_INCOMPLETE;
        }
        return CommonErrorCode.FORBIDDEN;
    }

    /** typ이 없으면 빈 문자열이다(Reactor의 map은 null을 돌려줄 수 없다). */
    static String typOf(Authentication authentication) {
        String typ = authentication instanceof JwtAuthenticationToken jwt ? jwt.getToken().getClaimAsString("typ") : null;
        return typ == null ? "" : typ;
    }

    /** 만료만 TOKEN_EXPIRED로 나눈다. 앱은 이 코드를 받으면 토큰을 다시 받는다. */
    private static boolean isExpired(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof JwtValidationException v) {
                // Spring Security JwtTimestampValidator의 오류 문구가 "Jwt expired at ..."이다.
                return v.getErrors().stream()
                        .anyMatch(err -> err.getDescription() != null && err.getDescription().startsWith("Jwt expired"));
            }
        }
        return false;
    }

    private static Mono<Access> accessOf(ServerWebExchange exchange) {
        return Flux.fromIterable(RULES.keySet())
                .concatMap(access -> matches(exchange, access).filter(Boolean::booleanValue).map(m -> access))
                .next()
                .defaultIfEmpty(Access.MEMBER);
    }

    private static Mono<Boolean> matches(ServerWebExchange exchange, Access access) {
        return Flux.fromIterable(RULES.getOrDefault(access, List.of()))
                .concatMap(matcher -> matcher.matches(exchange))
                .any(ServerWebExchangeMatcher.MatchResult::isMatch);
    }

    private static void rule(Access access, HttpMethod method, String... patterns) {
        List<ServerWebExchangeMatcher> matchers = RULES.computeIfAbsent(access, a -> new ArrayList<>());
        for (String pattern : patterns) {
            matchers.add(method == null
                    ? new PathPatternParserServerWebExchangeMatcher(pattern)
                    : new PathPatternParserServerWebExchangeMatcher(pattern, method));
        }
    }
}
