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

/** 회원(USER)과 가입 대기(ONBOARDING) 토큰의 세션을 Valkey의 지금 세션과 비교한다 (GW-01 · GW-02). */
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
    void USER_지금_세션이면_통과한다() {
        TestValkey.putSession("21", "sess-a", "USER");
        call("/api/v1/me/contracts", "USER", "21", "sess-a")
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Fake-Service", "contract")
                .expectHeader().valueEquals("X-Fake-Seen-X-Session-Id", "sess-a");
    }

    @Test
    void USER_다른_기기에서_로그인했으면_401_SESSION_REPLACED이고_서비스로_가지_않는다() {
        TestValkey.putSession("22", "sess-new", "USER");
        call("/api/v1/me/contracts", "USER", "22", "sess-old")
                .expectStatus().isEqualTo(401)
                .expectHeader().doesNotExist("X-Fake-Service")
                .expectBody().jsonPath("$.code").isEqualTo("SESSION_REPLACED");
    }

    @Test
    void USER_세션_키가_없으면_401_UNAUTHENTICATED이고_서비스로_가지_않는다() {
        TestValkey.deleteSession("23");
        call("/api/v1/me/contracts", "USER", "23", "sess-a")
                .expectStatus().isEqualTo(401)
                .expectHeader().doesNotExist("X-Fake-Service")
                .expectBody().jsonPath("$.code").isEqualTo("UNAUTHENTICATED");
    }

    @Test
    void USER_세션_번호가_없거나_공백이면_401_UNAUTHENTICATED이고_서비스로_가지_않는다() {
        TestValkey.putSession("24", "sess-a", "USER");
        call("/api/v1/me/contracts", "USER", "24", null)
                .expectStatus().isEqualTo(401)
                .expectHeader().doesNotExist("X-Fake-Service")
                .expectBody().jsonPath("$.code").isEqualTo("UNAUTHENTICATED");
        call("/api/v1/me/contracts", "USER", "24", "  ")
                .expectStatus().isEqualTo(401)
                .expectHeader().doesNotExist("X-Fake-Service")
                .expectBody().jsonPath("$.code").isEqualTo("UNAUTHENTICATED");
    }

    @Test
    void ONBOARDING_지금_세션이면_가입_경로를_통과한다() {
        TestValkey.putSession("25", "sess-onb-a", "ONBOARDING");
        call("/api/v1/me/accounts/candidates", "ONBOARDING", "25", "sess-onb-a")
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Fake-Service", "user")
                .expectHeader().valueEquals("X-Fake-Seen-X-User-Id", "25")
                .expectHeader().valueEquals("X-Fake-Seen-X-Session-Id", "sess-onb-a");
    }

    @Test
    void ONBOARDING_다른_기기에서_로그인했으면_401_SESSION_REPLACED이고_서비스로_가지_않는다() {
        TestValkey.putSession("26", "sess-onb-new", "ONBOARDING");
        call("/api/v1/me/accounts/candidates", "ONBOARDING", "26", "sess-onb-old")
                .expectStatus().isEqualTo(401)
                .expectHeader().doesNotExist("X-Fake-Service")
                .expectBody().jsonPath("$.code").isEqualTo("SESSION_REPLACED");
    }

    @Test
    void ONBOARDING_로그아웃으로_세션이_없으면_401_UNAUTHENTICATED이고_서비스로_가지_않는다() {
        TestValkey.deleteSession("27");
        call("/api/v1/me/accounts/candidates", "ONBOARDING", "27", "sess-onb-a")
                .expectStatus().isEqualTo(401)
                .expectHeader().doesNotExist("X-Fake-Service")
                .expectBody().jsonPath("$.code").isEqualTo("UNAUTHENTICATED");
    }

    @Test
    void ONBOARDING_세션_번호가_없거나_공백이면_401_UNAUTHENTICATED이고_서비스로_가지_않는다() {
        TestValkey.putSession("28", "sess-onb-a", "ONBOARDING");
        call("/api/v1/me", "ONBOARDING", "28", null)
                .expectStatus().isEqualTo(401)
                .expectHeader().doesNotExist("X-Fake-Service")
                .expectBody().jsonPath("$.code").isEqualTo("UNAUTHENTICATED");
        call("/api/v1/me", "ONBOARDING", "28", " ")
                .expectStatus().isEqualTo(401)
                .expectHeader().doesNotExist("X-Fake-Service")
                .expectBody().jsonPath("$.code").isEqualTo("UNAUTHENTICATED");
    }

    @Test
    void ONBOARDING이_USER로_승격된_뒤_이전_토큰으로_요청하면_401_UNAUTHENTICATED이고_서비스로_가지_않는다() {
        TestValkey.putSession("29", "sess-user-new", "USER");
        call("/api/v1/me/accounts/candidates", "ONBOARDING", "29", "sess-onb-old")
                .expectStatus().isEqualTo(401)
                .expectHeader().doesNotExist("X-Fake-Service")
                .expectBody().jsonPath("$.code").isEqualTo("UNAUTHENTICATED");
    }

    @Test
    void SIGNUP_가입_요청_토큰은_Valkey_세션_없이도_통과한다() {
        TestValkey.deleteSession("signup-30");
        client().put().uri("/api/v1/me/terms-agreements")
                .header("Authorization", "Bearer " + TestTokens.token("SIGNUP", "signup-30", null))
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Fake-Service", "user")
                .expectHeader().valueEquals("X-Fake-Seen-X-Signup-Id", "signup-30");
    }

    private WebTestClient.ResponseSpec call(String uri, String typ, String userId, String sid) {
        return client().get().uri(uri)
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
