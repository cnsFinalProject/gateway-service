package com.br.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

import com.br.gateway.support.FakeServices;
import com.br.gateway.support.TestTokens;
import com.br.gateway.support.TestValkey;

/** 토큰이 틀리거나 만료됐을 때와 서비스로 넘기는 헤더를 본다. 등급별 통과와 거절은 SpecApiTest가 본다. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AuthTest {

    static final FakeServices services =
            FakeServices.start("user", "contract", "document", "trade", "notification", "admin", "ai");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        services.register(registry);
        TestTokens.register(registry);
        TestValkey.register(registry);
    }

    @AfterAll
    static void stopServices() {
        services.close();
    }

    @Value("${local.server.port}")
    int port;

    @Test
    void 만료된_토큰은_401_TOKEN_EXPIRED() {
        client().get().uri("/api/v1/me/contracts")
                .header("Authorization", "Bearer " + TestTokens.expired("USER"))
                .exchange()
                .expectStatus().isEqualTo(401)
                .expectBody().jsonPath("$.code").isEqualTo("TOKEN_EXPIRED");
    }

    @Test
    void 다른_키로_서명한_토큰은_401_UNAUTHENTICATED() {
        client().get().uri("/api/v1/me/contracts")
                .header("Authorization", "Bearer " + TestTokens.signedByOtherKey("USER"))
                .exchange()
                .expectStatus().isEqualTo(401)
                .expectBody().jsonPath("$.code").isEqualTo("UNAUTHENTICATED");
    }

    @Test
    void 토큰_종류가_없는_토큰은_401_UNAUTHENTICATED() {
        client().get().uri("/api/v1/me/contracts")
                .header("Authorization", "Bearer " + TestTokens.withoutTyp())
                .exchange()
                .expectStatus().isEqualTo(401)
                .expectBody().jsonPath("$.code").isEqualTo("UNAUTHENTICATED");
    }

    @Test
    void 만료_시각이나_sub가_없거나_모르는_종류의_토큰은_401이고_서비스로_가지_않는다() {
        for (String token : List.of(TestTokens.withoutExp("USER"), TestTokens.withoutSub("USER"), TestTokens.of("ROOT"))) {
            for (String uri : List.of("/api/v1/me/contracts", "/api/v1/auth/identity-verifications")) {
                client().post().uri(uri)
                        .header("Authorization", "Bearer " + token)
                        .exchange()
                        .expectStatus().isEqualTo(401)
                        .expectHeader().doesNotExist("X-Fake-Service")
                        .expectBody().jsonPath("$.code").isEqualTo("UNAUTHENTICATED");
            }
        }
    }

    @Test
    void user_키로는_관리자_토큰을_만들_수_없다() {
        // iss가 맞으면 typ에서, iss를 꾸미면 서명에서 막힌다.
        expectUnauthenticated("/api/v1/admin/members", TestTokens.signedByUserKey(TestTokens.USER_ISSUER, "ADMIN"));
        expectUnauthenticated("/api/v1/admin/members", TestTokens.signedByUserKey(TestTokens.ADMIN_ISSUER, "ADMIN"));
    }

    @Test
    void admin_키로는_회원_토큰을_만들_수_없다() {
        expectUnauthenticated("/api/v1/me/contracts", TestTokens.signedByAdminKey(TestTokens.ADMIN_ISSUER, "USER"));
        expectUnauthenticated("/api/v1/me/contracts", TestTokens.signedByAdminKey(TestTokens.USER_ISSUER, "USER"));
    }

    @Test
    void iss가_없거나_모르는_값이면_401() {
        expectUnauthenticated("/api/v1/me/contracts", TestTokens.signedByUserKey(null, "USER"));
        expectUnauthenticated("/api/v1/me/contracts", TestTokens.signedByUserKey("unknown", "USER"));
    }

    @Test
    void 로그인_번호가_없는_관리자_토큰은_401() {
        expectUnauthenticated("/api/v1/admin/members", TestTokens.token("ADMIN", TestTokens.USER_ID, null));
    }

    @Test
    void 리프레시_토큰은_보호_주소에_사용할_수_없다() {
        expectUnauthenticated("/api/v1/me/contracts", TestTokens.signedByUserKey(TestTokens.USER_ISSUER, "REFRESH"));
        expectUnauthenticated("/api/v1/me", TestTokens.signedByUserKey(TestTokens.USER_ISSUER, "REFRESH"));
    }

    private void expectUnauthenticated(String uri, String token) {
        client().get().uri(uri)
                .header("Authorization", "Bearer " + token)
                .exchange()
                .expectStatus().isEqualTo(401)
                .expectHeader().doesNotExist("X-Fake-Service")
                .expectBody().jsonPath("$.code").isEqualTo("UNAUTHENTICATED");
    }

    @Test
    void 선택_주소는_토큰이_없으면_사용자_헤더_없이_넘기고_회원_토큰이면_붙인다() {
        client().post().uri("/api/v1/auth/identity-verifications")
                .header("X-User-Id", "999")
                .exchange()
                .expectStatus().isOk()
                .expectHeader().doesNotExist("X-Fake-Seen-X-User-Id");
        client().post().uri("/api/v1/auth/identity-verifications")
                .header("Authorization", "Bearer " + TestTokens.of("USER"))
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Fake-Seen-X-User-Id", TestTokens.USER_ID)
                .expectHeader().valueEquals("X-Fake-Seen-X-User-Role", "USER");
    }

    @Test
    void 공개_주소는_만료되거나_틀린_토큰을_실어도_확인하지_않는다() {
        client().post().uri("/api/v1/auth/token/refresh")
                .header("Authorization", "Bearer " + TestTokens.expired("USER"))
                .exchange()
                .expectStatus().isOk()
                .expectHeader().doesNotExist("X-Fake-Seen-X-User-Id");
        client().post().uri("/api/v1/auth/login")
                .header("Authorization", "Bearer not-a-token")
                .exchange()
                .expectStatus().isOk();
    }

    @Test
    void 선택_주소에_틀린_토큰을_실으면_401() {
        client().post().uri("/api/v1/auth/identity-verifications")
                .header("Authorization", "Bearer " + TestTokens.signedByOtherKey("USER"))
                .exchange()
                .expectStatus().isEqualTo(401)
                .expectBody().jsonPath("$.code").isEqualTo("UNAUTHENTICATED");
    }

    @Test
    void 가입_전용_토큰으로_회원_주소를_부르면_남은_단계를_알려_준다() {
        client().get().uri("/api/v1/me/contracts")
                .header("Authorization", "Bearer " + TestTokens.of("ONBOARDING"))
                .exchange()
                .expectStatus().isEqualTo(403)
                .expectBody()
                .jsonPath("$.code").isEqualTo("ONBOARDING_INCOMPLETE")
                .jsonPath("$.details.nextStep").isEqualTo("ACCOUNT")
                .jsonPath("$.traceId").isNotEmpty();
    }

    @Test
    void 회원_토큰이면_회원_번호_역할_세션_번호를_붙이고_기기_번호는_그대로_넘긴다() {
        client().get().uri("/api/v1/me/contracts")
                .header("Authorization", "Bearer " + TestTokens.of("USER"))
                .header("X-User-Role", "ADMIN")
                .header("X-Session-Id", "forged")
                .header("X-Device-Id", "device-1")
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Fake-Seen-X-User-Id", TestTokens.USER_ID)
                .expectHeader().valueEquals("X-Fake-Seen-X-User-Role", "USER")
                .expectHeader().valueEquals("X-Fake-Seen-X-Session-Id", TestTokens.SESSION_ID)
                .expectHeader().valueEquals("X-Fake-Seen-X-Device-Id", "device-1");
    }

    @Test
    void 앱이_꾸민_X_Client_Ip는_지우고_X_Forwarded_For_맨_끝_값을_넘긴다() {
        client().get().uri("/api/v1/me/contracts")
                .header("Authorization", "Bearer " + TestTokens.of("USER"))
                .header("X-Client-Ip", "198.51.100.1", "198.51.100.2")
                .header("X-Forwarded-For", "198.51.100.3, 203.0.113.40")
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Fake-Seen-X-Client-Ip", "203.0.113.40");
    }

    @Test
    void 토큰이_없는_공개_주소에도_확인한_IP를_넘긴다() {
        client().get().uri("/api/v1/terms")
                .header("X-Client-Ip", "198.51.100.1")
                .header("X-Forwarded-For", "203.0.113.41")
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Fake-Seen-X-Client-Ip", "203.0.113.41");
    }

    @Test
    void X_Forwarded_For가_없으면_접속한_주소를_넘긴다() {
        client().get().uri("/api/v1/me/contracts")
                .header("Authorization", "Bearer " + TestTokens.of("USER"))
                .header("X-Client-Ip", "198.51.100.1")
                .exchange()
                .expectStatus().isOk()
                .expectHeader().value("X-Fake-Seen-X-Client-Ip",
                        ip -> assertThat(ip).isIn("127.0.0.1", "0:0:0:0:0:0:0:1"));
    }

    @Test
    void Connection_헤더에_이름을_적어도_gateway가_붙인_헤더는_지워지지_않는다() {
        client().get().uri("/api/v1/me/contracts")
                .header("Authorization", "Bearer " + TestTokens.of("USER"))
                .header("Connection", "close, X-Client-Ip, X-User-Id")
                .header("X-Forwarded-For", "203.0.113.42")
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Fake-Seen-X-Client-Ip", "203.0.113.42")
                .expectHeader().valueEquals("X-Fake-Seen-X-User-Id", TestTokens.USER_ID);
    }

    @Test
    void 관리자_토큰이면_역할은_ADMIN이고_로그인_번호를_붙인다() {
        client().get().uri("/api/v1/admin/members")
                .header("Authorization", "Bearer " + TestTokens.of("ADMIN"))
                .header("X-Session-Id", "forged")
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Fake-Seen-X-User-Role", "ADMIN")
                .expectHeader().valueEquals("X-Fake-Seen-X-Session-Id", TestTokens.SESSION_ID);
    }

    @Test
    void 토큰_없이_표에_없는_주소를_부르면_401이고_서비스로_가지_않는다() {
        client().get().uri("/api/v1/internal/users/7/summary")
                .exchange()
                .expectStatus().isEqualTo(401)
                .expectBody().jsonPath("$.code").isEqualTo("UNAUTHENTICATED");
    }

    @Test
    void 상태_확인_주소는_토큰_없이_답한다() {
        client().get().uri("/actuator/health")
                .exchange()
                .expectStatus().isOk();
    }

    private WebTestClient client() {
        return WebTestClient.bindToServer()
                .baseUrl("http://localhost:" + port)
                .responseTimeout(Duration.ofSeconds(10))
                .build();
    }
}
