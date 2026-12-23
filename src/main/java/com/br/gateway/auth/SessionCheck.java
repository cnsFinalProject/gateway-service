package com.br.gateway.auth;

import java.util.List;

import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

import reactor.core.publisher.Mono;

/**
 * 회원(USER) 및 가입 대기(ONBOARDING) 토큰의 세션이 지금 세션인지 Valkey에서 확인한다 (gateway 준비 문서 5장, GW-01).
 * user-service는 해시 session:{userId}에 sid, refreshTokenHash, tokenType, deviceId를 기록하고,
 * 로그아웃·비밀번호 변경·재설정·탈퇴 때 키를 지운다.
 * 관리자(ADMIN) 토큰은 sid가 있는지만 본다(로그아웃 여부는 admin-service가 X-Session-Id로 확인).
 * 본인인증 전 가입 요청(SIGNUP) 토큰은 Valkey 세션을 대조하지 않고 기존 가입 요청 정책을 따른다.
 */
@Component
public class SessionCheck {

    private static final List<String> SESSION_FIELDS = List.of("sid", "tokenType");

    private final ReactiveStringRedisTemplate valkey;

    public SessionCheck(ReactiveStringRedisTemplate valkey) {
        this.valkey = valkey;
    }

    /**
     * 통과하면 빈 Mono.
     * - 세션 키 없음, sid 누락/공백, 또는 승격 등으로 tokenType 불일치: SessionEndedException (401 UNAUTHENTICATED)
     * - 동일 유형에서 다른 기기 로그인으로 sid 불일치: SessionReplacedException (401 SESSION_REPLACED)
     */
    public Mono<Void> verify(Jwt token) {
        String typ = token.getClaimAsString("typ");
        if (!"USER".equals(typ) && !"ONBOARDING".equals(typ) && !"ADMIN".equals(typ)) {
            return Mono.empty();
        }
        String sid = token.getClaimAsString("sid");
        if (sid == null || sid.isBlank()) {
            return Mono.error(SessionEndedException::new);
        }
        if ("ADMIN".equals(typ)) {
            return Mono.empty();
        }
        return valkey.<String, String>opsForHash().multiGet("session:" + token.getSubject(), SESSION_FIELDS)
                .switchIfEmpty(Mono.error(SessionEndedException::new))
                .flatMap(values -> {
                    if (values.size() < 2) {
                        return Mono.error(new SessionEndedException());
                    }
                    String currentSid = values.get(0);
                    String currentType = values.get(1);
                    if (currentSid == null || currentSid.isBlank()) {
                        return Mono.error(new SessionEndedException());
                    }
                    if (currentType != null && !currentType.isBlank() && !currentType.equals(typ)) {
                        return Mono.error(new SessionEndedException());
                    }
                    return currentSid.equals(sid)
                            ? Mono.<Void>empty()
                            : Mono.error(new SessionReplacedException());
                });
    }

    /** 로그아웃, 비밀번호 변경, 재설정, 탈퇴, 가입 승격으로 끝난 세션이거나 토큰에 세션 번호가 없음. 401 UNAUTHENTICATED */
    static class SessionEndedException extends AuthenticationException {
        SessionEndedException() {
            super("session ended");
        }
    }

    /** 다른 기기에서 로그인해 끝난 세션. 401 SESSION_REPLACED */
    static class SessionReplacedException extends AuthenticationException {
        SessionReplacedException() {
            super("session replaced");
        }
    }
}
