package com.br.gateway;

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

/** GET /health/<서비스>: 토큰 없이 gateway를 거쳐 Java 서비스는 /actuator/health, ai(FastAPI)는 /health까지 닿는지 본다. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class HealthTest {

    static final List<String> ACTUATOR_NAMES = List.of("user", "contract", "trade", "notification", "admin");

    // document는 꺼진 서비스로 둔다.
    static final FakeServices services =
            FakeServices.start("user", "contract", "document", "trade", "notification", "admin", "ai")
                    .down("document");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        services.register(registry);
        TestTokens.register(registry);
        TestValkey.register(registry);
    }

    @AfterAll
    static void stop() {
        services.close();
    }

    @Value("${local.server.port}")
    int port;

    @Test
    void 토큰_없이_서비스마다_헬스_경로로_넘긴다() {
        for (String name : ACTUATOR_NAMES) {
            client().get().uri("/health/" + name).exchange()
                    .expectStatus().isOk()
                    .expectHeader().valueEquals("X-Fake-Service", name)
                    .expectHeader().valueEquals("X-Fake-Path", "/actuator/health");
        }
        client().get().uri("/health/ai").exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Fake-Service", "ai")
                .expectHeader().valueEquals("X-Fake-Path", "/health");
    }

    @Test
    void 꺼진_서비스는_503_UPSTREAM_UNAVAILABLE() {
        client().get().uri("/health/document").exchange()
                .expectStatus().isEqualTo(503)
                .expectBody().jsonPath("$.code").isEqualTo("UPSTREAM_UNAVAILABLE");
    }

    @Test
    void 표에_없는_서비스는_404() {
        client().get().uri("/health/bank").exchange().expectStatus().isNotFound();
    }

    private WebTestClient client() {
        return WebTestClient.bindToServer().baseUrl("http://localhost:" + port).build();
    }
}
