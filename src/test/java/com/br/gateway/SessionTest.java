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
import com.br.gateway.support.TestValkey;

/** 회원 토큰의 세션을 Valkey의 지금 세션과 비교한다 (gateway 준비 문서 5장 표). */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class SessionTest {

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
    void 지금_세션이면_통과한다() {
        TestValkey.putSession("21", "sess-a");
        call("USER", "21", "sess-a").expectStatus().isOk();
    }

    @Test
    void 다른_기기에서_로그인했으면_401_SESSION_REPLACED() {
        TestValkey.putSession("22", "sess-new");
        call("USER", "22", "sess-old")
                .expectStatus().isEqualTo(401)
                .expectBody().jsonPath("$.code").isEqualTo("SESSION_REPLACED");
    }

    @Test
    void 세션_키가_없으면_401_UNAUTHENTICATED() {
        call("USER", "23", "sess-a")
                .expectStatus().isEqualTo(401)
                .expectBody().jsonPath("$.code").isEqualTo("UNAUTHENTICATED");
    }

    @Test
    void 세션_번호가_없는_회원_토큰은_401_UNAUTHENTICATED() {
        TestValkey.putSession("24", "sess-a");
        call("USER", "24", null)
                .expectStatus().isEqualTo(401)
                .expectBody().jsonPath("$.code").isEqualTo("UNAUTHENTICATED");
    }

    @Test
    void 가입_전용_토큰은_세션을_확인하지_않는다() {
        client().get().uri("/api/v1/me")
                .header("Authorization", "Bearer " + TestTokens.token("ONBOARDING", "25", "sess-a"))
                .exchange()
                .expectStatus().isOk();
    }

    private WebTestClient.ResponseSpec call(String typ, String userId, String sid) {
        return client().get().uri("/api/v1/me/contracts")
                .header("Authorization", "Bearer " + TestTokens.token(typ, userId, sid))
                .exchange();
    }

    private WebTestClient client() {
        return WebTestClient.bindToServer()
                .baseUrl("http://localhost:" + port)
                .responseTimeout(Duration.ofSeconds(10))
                .build();
    }
}
