package com.br.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

import com.br.gateway.support.FakeServices;
import com.br.gateway.support.TestTokens;
import com.br.gateway.support.TestValkey;

/** 요청마다 남기는 한 줄 (INF-06, NFR-16). */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ExtendWith(OutputCaptureExtension.class)
class AccessLogTest {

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
    void 메서드_경로_상태_traceId_userId를_남기고_토큰과_쿼리는_남기지_않는다(CapturedOutput output) {
        String token = TestTokens.of("USER");
        String traceId = client().get().uri("/api/v1/join/invitee?loginId=secret-id")
                .header("Authorization", "Bearer " + token)
                .exchange()
                .expectStatus().isOk()
                .returnResult(String.class).getResponseHeaders().getFirst("X-Trace-Id");

        String line = lineWith(output, traceId);
        assertThat(line).contains("GET /api/v1/join/invitee 200").contains("userId=" + TestTokens.USER_ID);
        assertThat(output.getOut()).doesNotContain(token).doesNotContain("secret-id");
    }

    @Test
    void 권한_거절도_회원_번호와_함께_남긴다(CapturedOutput output) {
        String traceId = client().get().uri("/api/v1/admin/members")
                .header("Authorization", "Bearer " + TestTokens.of("USER"))
                .exchange()
                .expectStatus().isForbidden()
                .returnResult(String.class).getResponseHeaders().getFirst("X-Trace-Id");

        assertThat(lineWith(output, traceId)).contains("GET /api/v1/admin/members 403").contains("userId=" + TestTokens.USER_ID);
    }

    @Test
    void 경로에_든_아이디와_QR_값은_가린다(CapturedOutput output) {
        String availability = client().get().uri("/api/v1/auth/login-ids/hong123/availability")
                .exchange().returnResult(String.class).getResponseHeaders().getFirst("X-Trace-Id");
        String join = client().post().uri("/api/v1/join/qr-secret-value")
                .header("Authorization", "Bearer " + TestTokens.of("USER"))
                .exchange().returnResult(String.class).getResponseHeaders().getFirst("X-Trace-Id");

        assertThat(lineWith(output, availability)).contains("/api/v1/auth/login-ids/*/availability");
        assertThat(lineWith(output, join)).contains("POST /api/v1/join/* ");
        assertThat(output.getOut()).doesNotContain("hong123").doesNotContain("qr-secret-value");
    }

    @Test
    void 라우트가_없는_404_응답도_실제_상태_코드로_남긴다(CapturedOutput output) {
        String traceId = client().get().uri("/api/v1/not-a-real-route")
                .header("Authorization", "Bearer " + TestTokens.of("USER"))
                .exchange()
                .expectStatus().isNotFound()
                .returnResult(String.class).getResponseHeaders().getFirst("X-Trace-Id");

        assertThat(lineWith(output, traceId)).contains("GET /api/v1/not-a-real-route 404");
    }

    /** 로그는 응답이 끝난 뒤 남으므로 잠시 기다린다. */
    private static String lineWith(CapturedOutput output, String traceId) {
        long until = System.currentTimeMillis() + 3000;
        while (System.currentTimeMillis() < until) {
            for (String line : output.getOut().split("\\R")) {
                if (line.contains(" access ") && line.contains("traceId=" + traceId)) {
                    return line;
                }
            }
            Thread.onSpinWait();
        }
        throw new AssertionError("traceId=" + traceId + " access 로그가 없음");
    }

    private WebTestClient client() {
        return WebTestClient.bindToServer()
                .baseUrl("http://localhost:" + port)
                .responseTimeout(Duration.ofSeconds(10))
                .build();
    }
}
