package com.br.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.EntityExchangeResult;
import org.springframework.test.web.reactive.server.WebTestClient;

import com.br.gateway.support.FakeServices;
import com.br.gateway.support.TestTokens;
import com.br.gateway.support.TestValkey;

/** gateway가 직접 만드는 오류(404, 503)의 모양과 traceId 처리를 본다. 요청은 모두 회원 토큰을 싣는다. */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.cloud.gateway.server.webflux.httpclient.response-timeout=1s")
class ErrorResponseTest {

    // document는 꺼진 서비스로 둔다.
    static final FakeServices services =
            FakeServices.start("user", "contract", "document", "trade", "notification", "admin", "ai")
                    .down("document");

    @DynamicPropertySource
    static void serviceUrls(DynamicPropertyRegistry registry) {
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
    void 표에_없는_경로는_404_NOT_FOUND() {
        expectGatewayError(HttpMethod.GET, "/api/v1/unknown", 404, "NOT_FOUND");
    }

    @Test
    void 경로는_있어도_명세에_없는_메서드면_404() {
        expectGatewayError(HttpMethod.DELETE, "/api/v1/contracts/7", 404, "NOT_FOUND");
    }

    @Test
    void api_v1_접두어가_없으면_404() {
        expectGatewayError(HttpMethod.GET, "/me/contracts", 404, "NOT_FOUND");
    }

    @Test
    void 내부_API는_밖으로_열지_않는다() {
        expectGatewayError(HttpMethod.GET, "/internal/users/7/summary", 404, "NOT_FOUND");
        expectGatewayError(HttpMethod.GET, "/api/v1/internal/users/7/summary", 404, "NOT_FOUND");
    }

    @Test
    void 꺼진_서비스는_503_UPSTREAM_UNAVAILABLE() {
        expectGatewayError(HttpMethod.GET, "/api/v1/documents/7", 503, "UPSTREAM_UNAVAILABLE");
    }

    @Test
    void 응답_제한_시간을_넘기면_503_UPSTREAM_UNAVAILABLE() {
        client().get().uri("/api/v1/me/summary")
                .header("X-Test-Delay-Ms", "2500")
                .exchange()
                .expectStatus().isEqualTo(503)
                .expectBody().jsonPath("$.code").isEqualTo("UPSTREAM_UNAVAILABLE");
    }

    @Test
    void 서비스가_돌려준_오류는_그대로_전달한다() {
        client().post().uri("/api/v1/contracts/7/agree")
                .header("X-Test-Status", "409")
                .exchange()
                .expectStatus().isEqualTo(409)
                .expectBody().jsonPath("$.code").isEqualTo("FROM_CONTRACT");
    }

    @Test
    void 밖에서_온_traceId는_버리고_새로_만든_값을_서비스와_응답에_같이_쓴다() {
        EntityExchangeResult<byte[]> result = client().get().uri("/api/v1/me/contracts")
                .header("X-Trace-Id", "forged-by-client")
                .exchange()
                .expectStatus().isOk()
                .expectBody().returnResult();

        String seenByService = result.getResponseHeaders().getFirst("X-Fake-Seen-Trace-Id");
        String returnedToApp = result.getResponseHeaders().getFirst("X-Trace-Id");

        assertThat(seenByService).matches("[0-9a-f]{32}");
        assertThat(returnedToApp).isEqualTo(seenByService);
        assertThat(result.getResponseHeaders().get("X-Trace-Id")).hasSize(1);
    }

    @Test
    void 상태_확인_주소는_gateway가_직접_답한다() {
        client().get().uri("/actuator/health")
                .exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.status").isEqualTo("UP");
    }

    private void expectGatewayError(HttpMethod method, String path, int status, String code) {
        EntityExchangeResult<byte[]> result = client().method(method).uri(path)
                .exchange()
                .expectStatus().isEqualTo(status)
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_JSON)
                .expectBody()
                .jsonPath("$.code").isEqualTo(code)
                .jsonPath("$.message").isNotEmpty()
                .jsonPath("$.fieldErrors").isArray()
                .jsonPath("$.details").exists()
                .returnResult();

        String headerTraceId = result.getResponseHeaders().getFirst("X-Trace-Id");
        String body = new String(result.getResponseBodyContent(), java.nio.charset.StandardCharsets.UTF_8);
        assertThat(headerTraceId).matches("[0-9a-f]{32}");
        assertThat(body).contains("\"traceId\":\"" + headerTraceId + "\"");
    }

    private WebTestClient client() {
        return WebTestClient.bindToServer()
                .baseUrl("http://localhost:" + port)
                .responseTimeout(Duration.ofSeconds(10))
                .defaultHeader("Authorization", "Bearer " + TestTokens.of("USER"))
                .build();
    }
}
