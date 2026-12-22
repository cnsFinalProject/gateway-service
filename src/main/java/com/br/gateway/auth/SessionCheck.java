package com.br.gateway.auth;

import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

import reactor.core.publisher.Mono;

/**
 * 회원 토큰의 세션이 지금 세션인지 Valkey에서 확인한다 (gateway 준비 문서 5장).
 * JWT를 쓰는 상황에서 강제 로그아웃 및 토큰만료 시키기 위해서 Valkey에 JWT 토큰 등록
 * user가 로그인할 때 해시 session:{userId}에 sid, did를 쓰고, 로그아웃, 비밀번호 변경, 재설정, 탈퇴 때 키를 지운다 (가안).
 * 관리자 토큰은 sid가 있는지만 본다. 로그아웃했는지는 admin-service가 X-Session-Id로 확인한다.
 * 가입 전용 토큰은 확인하지 않는다. 세션 검증은 user와 맞춘 뒤에 더한다.
 */
@Component
public class SessionCheck {

    private final ReactiveStringRedisTemplate valkey;

    public SessionCheck(ReactiveStringRedisTemplate valkey) {
        this.valkey = valkey;
    }

    /** 통과하면 빈 Mono. 키가 없으면 SessionEndedException, sid가 다르면 SessionReplacedException. */
    public Mono<Void> verify(Jwt token) {
        String typ = token.getClaimAsString("typ");
        if (!"USER".equals(typ) && !"ADMIN".equals(typ)) {
            return Mono.empty();
        }
        String sid = token.getClaimAsString("sid");
        if (sid == null) {
            return Mono.error(SessionEndedException::new);
        }
        if ("ADMIN".equals(typ)) {
            return Mono.empty();
        }
        return valkey.<String, String>opsForHash().get("session:" + token.getSubject(), "sid")
                .switchIfEmpty(Mono.error(SessionEndedException::new))
                .flatMap(current -> current.equals(sid) ? Mono.<Void>empty() : Mono.error(new SessionReplacedException()));
    }

    /** 로그아웃, 비밀번호 변경, 재설정, 탈퇴로 끝난 세션이거나 토큰에 세션 번호가 없음. 401 UNAUTHENTICATED */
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
