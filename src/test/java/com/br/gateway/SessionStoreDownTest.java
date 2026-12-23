package com.br.gateway;

import java.time.Duration;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

import com.br.gateway.support.FakeServices;
import com.br.gateway.support.TestTokens;

/** Valkey가 답하지 않으면 통과시키지 않고 503으로 막는다. 공개 주소와 상태 확인은 계속 답한다. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class SessionStoreDownTest {

    static final FakeServices services =
            FakeServices.start("user", "contract", "document", "trade", "notification", "admin", "ai");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        services.register(registry);
        TestTokens.register(registry);
        // 아무도 듣지 않는 포트
        registry.add("VALKEY_HOST", () -> "localhost");
        registry.add("VALKEY_PORT", () -> FakeServices.unusedPort());
        registry.add("VALKEY_PASSWORD", () -> "");
        registry.add("VALKEY_SSL", () -> false);
    }

    @AfterAll
    static void stopServices() {
        services.close();
    }

    @Value("${local.server.port}")
    int port;

    @Test
    void 회원_주소는_503_UPSTREAM_UNAVAILABLE() {
        client().get().uri("/api/v1/me/contracts")
                .header("Authorization", "Bearer " + TestTokens.of("USER"))
                .exchange()
                .expectStatus().isEqualTo(503)
                .expectBody().jsonPath("$.code").isEqualTo("UPSTREAM_UNAVAILABLE");
    }

    @Test
    void 가입_대기_토큰도_Valkey_장애_시_503_UPSTREAM_UNAVAILABLE() {
        client().get().uri("/api/v1/me/accounts/candidates")
                .header("Authorization", "Bearer " + TestTokens.of("ONBOARDING"))
                .exchange()
                .expectStatus().isEqualTo(503)
                .expectBody().jsonPath("$.code").isEqualTo("UPSTREAM_UNAVAILABLE");
    }

    @Test
    void 공개_주소와_상태_확인은_답한다() {
        // 요청 수 제한은 Valkey가 답하지 않으면 세지 않고 통과시킨다.
        client().get().uri("/api/v1/terms").exchange().expectStatus().isOk();
        client().post().uri("/api/v1/auth/login").exchange().expectStatus().isOk();
        client().get().uri("/actuator/health").exchange().expectStatus().isOk();
    }

    private WebTestClient client() {
        return WebTestClient.bindToServer()
                .baseUrl("http://localhost:" + port)
                .responseTimeout(Duration.ofSeconds(10))
                .build();
    }
}
