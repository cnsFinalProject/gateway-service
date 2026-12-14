package com.br.gateway;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

import com.br.gateway.support.FakeServices;

/** API 명세서 API 목록의 메서드와 경로가 모두 맞는 서비스로, /api/v1을 떼지 않은 채 넘어가는지 본다. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RoutingTest {

    static final FakeServices services =
            FakeServices.start("user", "contract", "document", "trade", "notification", "admin", "ai");

    @DynamicPropertySource
    static void serviceUrls(DynamicPropertyRegistry registry) {
        services.register(registry);
    }

    @AfterAll
    static void stopServices() {
        services.close();
    }

    @Value("${local.server.port}")
    int port;

    @ParameterizedTest(name = "{0} {2} {3} -> {1}")
    @MethodSource("specApis")
    void 명세의_API는_담당_서비스로_간다(String apiId, String service, String method, String path) {
        String concretePath = "/api/v1" + path.replaceAll("\\{[^}]+}", "7");

        client().method(HttpMethod.valueOf(method))
                .uri(concretePath)
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Fake-Service", service)
                .expectHeader().valueEquals("X-Fake-Method", method)
                .expectHeader().valueEquals("X-Fake-Path", concretePath);
    }

    static Stream<Arguments> specApis() throws IOException {
        InputStream in = RoutingTest.class.getResourceAsStream("/spec-apis.csv");
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            return reader.lines()
                    .filter(line -> !line.isBlank() && !line.startsWith("#"))
                    .map(line -> line.split(","))
                    .map(cols -> Arguments.of(cols[0], cols[1], cols[2], cols[3]))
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
