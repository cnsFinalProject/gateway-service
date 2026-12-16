package com.br.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.EntityExchangeResult;
import org.springframework.test.web.reactive.server.WebTestClient;

import com.br.gateway.support.FakeServices;
import com.br.gateway.support.TestTokens;
import com.br.gateway.support.TestValkey;

/**
 * API 명세서 API 목록 전부를 토큰 없음과 토큰 4종으로 불러 본다.
 * 등급에 맞으면 담당 서비스로 같은 메서드와 경로(/api/v1 포함)로 가고, 토큰에서 꺼낸 헤더가 붙는다.
 * 등급에 맞지 않으면 gateway 준비 문서 3장 표의 오류로 막힌다.
 * 이 테스트가 SecurityConfig의 등급 규칙과 application.yaml의 라우팅 표가 명세와 같은지 함께 지킨다.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class SpecApiTest {

    static final List<String> TOKENS = List.of("NONE", "SIGNUP", "ONBOARDING", "USER", "ADMIN");

    // 등급마다 통과하는 토큰 (gateway 준비 문서 3장)
    static final Map<String, List<String>> ALLOWED = Map.of(
            "PUBLIC", TOKENS,
            "OPTIONAL", List.of("NONE", "USER"),
            "SIGNUP", List.of("SIGNUP"),
            "ONBOARDING_ONLY", List.of("ONBOARDING"),
            "ONBOARDING_OR_MEMBER", List.of("ONBOARDING", "USER"),
            "MEMBER", List.of("USER"),
            "ADMIN", List.of("ADMIN"));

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

    static int calls;

    @ParameterizedTest(name = "{0} {2} {3} ({4}) -> {1}")
    @MethodSource("specApis")
    void 명세의_API는_등급대로_통과하고_담당_서비스로_간다(String apiId, String service, String method, String path, String access) {
        String concretePath = "/api/v1" + path.replaceAll("\\{[^}]+}", "7");

        for (String token : TOKENS) {
            WebTestClient.RequestHeadersSpec<?> request = client().method(HttpMethod.valueOf(method))
                    .uri(concretePath)
                    // 앱이 보낸 사용자 헤더는 믿지 않는다.
                    .header("X-User-Id", "999")
                    .header("X-Signup-Id", "999")
                    // 요청 수 제한(1분에 10번)에 걸리지 않게 요청마다 다른 IP로 부른다.
                    .header("X-Forwarded-For", "10.9." + (calls / 250) + "." + (calls++ % 250 + 1));
            String bearer = TestTokens.of(token);
            if (bearer != null) {
                request = request.header("Authorization", "Bearer " + bearer);
            }
            EntityExchangeResult<byte[]> result = request.exchange().expectBody().returnResult();
            String expected = expected(access, token);
            String body = new String(result.getResponseBodyContent(), StandardCharsets.UTF_8);
            String what = apiId + " 토큰 " + token;

            if (expected.equals("PASS")) {
                HttpHeaders headers = result.getResponseHeaders();
                assertThat(result.getStatus().value()).as(what).isEqualTo(200);
                assertThat(headers.getFirst("X-Fake-Service")).as(what).isEqualTo(service);
                assertThat(headers.getFirst("X-Fake-Method")).as(what).isEqualTo(method);
                assertThat(headers.getFirst("X-Fake-Path")).as(what).isEqualTo(concretePath);
                // 공개 주소는 토큰을 보지 않으므로 사용자 헤더를 붙이지 않는다.
                boolean readsToken = !access.equals("PUBLIC");
                assertThat(headers.getFirst("X-Fake-Seen-X-User-Id")).as(what)
                        .isEqualTo(readsToken && List.of("ONBOARDING", "USER", "ADMIN").contains(token) ? TestTokens.USER_ID : null);
                assertThat(headers.getFirst("X-Fake-Seen-X-Signup-Id")).as(what)
                        .isEqualTo(readsToken && token.equals("SIGNUP") ? TestTokens.SIGNUP_ID : null);
            } else {
                int status = expected.equals("UNAUTHENTICATED") ? 401 : 403;
                assertThat(result.getStatus().value()).as(what).isEqualTo(status);
                assertThat(body).as(what).contains("\"code\":\"" + expected + "\"");
            }
        }
    }

    /** 통과면 PASS, 아니면 오류 코드 (gateway 준비 문서 3장 "등급에 맞지 않을 때"). */
    static String expected(String access, String token) {
        if (ALLOWED.get(access).contains(token)) {
            return "PASS";
        }
        if (token.equals("NONE")) {
            return "UNAUTHENTICATED";
        }
        if (access.equals("ADMIN")) {
            return "FORBIDDEN";
        }
        if (token.equals("SIGNUP")) {
            return "UNAUTHENTICATED";
        }
        if (token.equals("ONBOARDING") && access.equals("MEMBER")) {
            return "ONBOARDING_INCOMPLETE";
        }
        return "FORBIDDEN";
    }

    static Stream<Arguments> specApis() throws IOException {
        InputStream in = SpecApiTest.class.getResourceAsStream("/spec-apis.csv");
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            return reader.lines()
                    .filter(line -> !line.isBlank() && !line.startsWith("#"))
                    .map(line -> line.split(","))
                    .map(cols -> Arguments.of(cols[0], cols[1], cols[2], cols[3], cols[4]))
                    .toList()
                    .stream();
        }
    }

    private WebTestClient client() {
        return WebTestClient.bindToServer()
                .baseUrl("http://localhost:" + port)
                .responseTimeout(Duration.ofSeconds(10))
                .build();
    }
}
