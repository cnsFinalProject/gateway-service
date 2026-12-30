package com.br.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntFunction;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.reactive.socket.WebSocketMessage;
import org.springframework.web.reactive.socket.client.ReactorNettyWebSocketClient;

import com.br.gateway.support.FakeServices;
import com.br.gateway.support.TestTokens;
import com.br.gateway.support.TestValkey;

import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

/** 4단계: 요청 수 제한, 관리자 웹 CORS, /ws 전달 (gateway 준비 문서 9장). */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class EdgeTest {

    static final String ADMIN_WEB = "https://admin.example.test";

    @TestConfiguration(proxyBeanMethods = false)
    static class FixedClockConfig {
        @Bean
        Clock clock() {
            return Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC);
        }
    }

    static final FakeServices services =
            FakeServices.start("user", "contract", "document", "trade", "notification", "admin", "ai");

    // notification의 STOMP 자리. 연결 요청에서 받은 X-User-Id를 먼저 보내고, 받은 글을 그대로 돌려준다.
    static final DisposableServer notificationWs = HttpServer.create().host("localhost").port(0)
            .route(routes -> routes.ws("/ws", (in, out) -> out.sendString(
                    Mono.just(String.valueOf(in.headers().get("X-User-Id"))).concatWith(in.receive().asString()))))
            .bindNow();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        services.register(registry);
        TestTokens.register(registry);
        TestValkey.register(registry);
        registry.add("NOTIFICATION_WS_URL", () -> "ws://localhost:" + notificationWs.port());
        registry.add("ADMIN_WEB_ORIGIN", () -> ADMIN_WEB);
    }

    @AfterAll
    static void stop() {
        services.close();
        notificationWs.disposeNow();
    }

    @Value("${local.server.port}")
    int port;

    @Test
    void 로그인은_마지막_IP로_세고_같은_IP의_토큰_재발급은_별도로_60번까지_허용한다() {
        WebTestClient client = client();
        String ip = "203.0.113.7";
        assertLimit(60, i -> client.post().uri("/api/v1/auth/login")
                .header("X-Forwarded-For", "198.51.100." + i + ", " + ip).exchange());
        client.post().uri("/api/v1/auth/login").header("X-Forwarded-For", "203.0.113.8")
                .exchange().expectStatus().isOk();
        assertLimit(60, i -> client.post().uri("/api/v1/auth/token/refresh")
                .header("X-Forwarded-For", ip).exchange());
    }

    @Test
    void 아이디_중복확인과_약관_조회는_같은_IP에서도_각각_1분에_60번까지_허용한다() {
        WebTestClient client = client();
        String ip = "203.0.113.20";
        assertLimit(60, i -> client.get().uri("/api/v1/auth/login-ids/{loginId}/availability", "user" + i)
                .header("X-Forwarded-For", ip).exchange());
        assertLimit(60, i -> client.get().uri("/api/v1/terms")
                .header("X-Forwarded-For", ip).exchange());
    }

    @Test
    void 초대_대상_조회는_회원당_1분에_20번() {
        TestValkey.putSession("31", "sess-a");
        TestValkey.putSession("32", "sess-a");
        for (int i = 0; i < 20; i++) {
            invitee("31").expectStatus().isOk();
        }
        invitee("31").expectStatus().isEqualTo(429).expectBody().jsonPath("$.code").isEqualTo("RATE_LIMITED");
        invitee("32").expectStatus().isOk();
    }

    @Test
    void 초대_보내기는_회원당_1분에_10번이고_QR_스캔은_막지_않는다() {
        TestValkey.putSession("34", "sess-a");
        TestValkey.putSession("35", "sess-a");
        for (int i = 0; i < 10; i++) {
            contractPost("34", "/api/v1/join").expectStatus().isOk();
        }
        contractPost("34", "/api/v1/join")
                .expectStatus().isEqualTo(429)
                .expectHeader().doesNotExist("X-Fake-Service")
                .expectBody().jsonPath("$.code").isEqualTo("RATE_LIMITED");
        contractPost("35", "/api/v1/join").expectStatus().isOk();
        contractPost("34", "/api/v1/join/qr-token").expectStatus().isOk();
    }

    @Test
    void 비밀번호_확인은_회원당_1분에_10번() {
        TestValkey.putSession("33", "sess-a");
        assertLimit(10, i -> passwordCheck());
    }

    @Test
    void 본인인증은_IP당_1분에_10번() {
        WebTestClient client = client();
        assertLimit(10, i -> client.post().uri("/api/v1/auth/identity-verifications")
                .header("X-Forwarded-For", "203.0.113.21").exchange());
    }

    @Test
    void 관리자_토큰_재발급도_IP당_1분에_10번() {
        WebTestClient client = client();
        assertLimit(10, i -> client.post().uri("/api/v1/admin/auth/token/refresh")
                .header("X-Forwarded-For", "203.0.113.30").exchange());
    }

    @Test
    void 요청_수_제한_키는_원자적으로_TTL이_설정되고_TTL이_빠진_키도_복구된다() {
        WebTestClient client = client();
        String ip = "203.0.113.45";
        long minuteBucket = Instant.parse("2026-12-01T00:00:00Z").getEpochSecond() / 60;
        String key = "rate:user-public-terms:ip:" + ip + ":" + minuteBucket;

        client.get().uri("/api/v1/terms").header("X-Forwarded-For", ip)
                .exchange().expectStatus().isOk();
        assertThat(TestValkey.ttl(key)).isBetween(1L, 60L);

        // 기존 TTL 누락 키가 있더라도 다음 요청 시 TTL을 복구한다.
        TestValkey.persist(key);
        assertThat(TestValkey.ttl(key)).isEqualTo(-1L);

        client.get().uri("/api/v1/terms").header("X-Forwarded-For", ip)
                .exchange().expectStatus().isOk();
        assertThat(TestValkey.ttl(key)).isBetween(1L, 60L);
    }

    @Test
    void 관리자_웹의_사전_요청은_토큰_없이_허용하고_다른_웹_주소와_비관리자_경로는_막는다() {
        preflight(ADMIN_WEB)
                .expectStatus().isOk()
                .expectHeader().valueEquals("Access-Control-Allow-Origin", ADMIN_WEB);
        preflight("https://evil.example.test").expectStatus().isForbidden();
        client().options().uri("/api/v1/me/contracts")
                .header("Origin", ADMIN_WEB)
                .header("Access-Control-Request-Method", "GET")
                .header("Access-Control-Request-Headers", "Authorization")
                .exchange()
                .expectHeader().doesNotExist("Access-Control-Allow-Origin");
        client().get().uri("/api/v1/admin/members")
                .header("Origin", ADMIN_WEB)
                .header("Authorization", "Bearer " + TestTokens.of("ADMIN"))
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("Access-Control-Allow-Origin", ADMIN_WEB)
                .expectHeader().valueEquals("Access-Control-Expose-Headers", "X-Trace-Id");
    }

    @Test
    void 앱은_토큰을_실어_gateway_주소로_웹소켓을_연결하고_notification은_확인된_회원_번호를_받는다() {
        TestValkey.putSession("41", "sess-a");
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(TestTokens.token("USER", "41", "sess-a"));
        headers.set("X-User-Id", "999"); // 앱이 보낸 값은 지워지고 토큰의 값으로 바뀐다

        List<String> received = new ArrayList<>();
        new ReactorNettyWebSocketClient()
                .execute(URI.create("ws://localhost:" + port + "/ws"), headers, session -> session
                        .send(Mono.just(session.textMessage("CONNECT")))
                        .thenMany(session.receive().take(2).map(WebSocketMessage::getPayloadAsText).doOnNext(received::add))
                        .then())
                .block(Duration.ofSeconds(10));
        assertThat(received).containsExactly("41", "CONNECT");
    }

    @Test
    void 토큰_없이_웹소켓을_연결하면_401() {
        assertThatThrownBy(() -> new ReactorNettyWebSocketClient()
                .execute(URI.create("ws://localhost:" + port + "/ws"), session -> session.receive().then())
                .block(Duration.ofSeconds(10)))
                .hasMessageContaining("401");
    }

    private void assertLimit(int limit, IntFunction<WebTestClient.ResponseSpec> request) {
        for (int i = 1; i <= limit; i++) {
            request.apply(i).expectStatus().isOk().expectBody().returnResult();
        }
        request.apply(limit + 1)
                .expectStatus().isEqualTo(429)
                .expectHeader().doesNotExist("X-Fake-Service")
                .expectBody().jsonPath("$.code").isEqualTo("RATE_LIMITED");
    }

    private WebTestClient.ResponseSpec contractPost(String userId, String path) {
        return client().post().uri(path)
                .header("Authorization", "Bearer " + TestTokens.token("USER", userId, "sess-a"))
                .exchange();
    }

    private WebTestClient.ResponseSpec passwordCheck() {
        return client().post().uri("/api/v1/me/password/verifications")
                .header("Authorization", "Bearer " + TestTokens.token("USER", "33", "sess-a"))
                .exchange();
    }

    private WebTestClient.ResponseSpec invitee(String userId) {
        return client().get().uri("/api/v1/join/invitee?loginId=someone")
                .header("Authorization", "Bearer " + TestTokens.token("USER", userId, "sess-a"))
                .exchange();
    }

    private WebTestClient.ResponseSpec preflight(String origin) {
        return client().options().uri("/api/v1/admin/members")
                .header("Origin", origin)
                .header("Access-Control-Request-Method", "GET")
                .header("Access-Control-Request-Headers", "Authorization")
                .exchange();
    }

    private WebTestClient client() {
        return WebTestClient.bindToServer()
                .baseUrl("http://localhost:" + port)
                .responseTimeout(Duration.ofSeconds(10))
                .build();
    }
}
