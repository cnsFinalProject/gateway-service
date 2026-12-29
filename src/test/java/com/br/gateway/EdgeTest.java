package com.br.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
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
    void 로그인은_IP당_1분에_10번이고_X_Forwarded_For_앞부분을_바꿔도_같이_센다() {
        for (int i = 1; i <= 10; i++) {
            login("198.51.100." + i + ", 203.0.113.7").expectStatus().isOk();
        }
        login("198.51.100.99, 203.0.113.7")
                .expectStatus().isEqualTo(429)
                .expectHeader().doesNotExist("X-Fake-Service")
                .expectBody().jsonPath("$.code").isEqualTo("RATE_LIMITED");
        login("203.0.113.8").expectStatus().isOk();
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
    void 비밀번호_확인은_회원당_1분에_10번이고_공개_API는_모두_센다() {
        TestValkey.putSession("33", "sess-a");
        for (int i = 0; i < 10; i++) {
            passwordCheck().expectStatus().isOk();
        }
        passwordCheck().expectStatus().isEqualTo(429).expectBody().jsonPath("$.code").isEqualTo("RATE_LIMITED");

        for (int i = 0; i < 10; i++) {
            client().get().uri("/api/v1/terms").header("X-Forwarded-For", "203.0.113.20").exchange().expectStatus().isOk();
        }
        client().get().uri("/api/v1/terms").header("X-Forwarded-For", "203.0.113.20").exchange().expectStatus().isEqualTo(429);
    }

    @Test
    void 관리자_토큰_재발급도_IP당_1분에_10번() {
        for (int i = 0; i < 10; i++) {
            adminRefresh().expectStatus().isOk();
        }
        adminRefresh().expectStatus().isEqualTo(429).expectBody().jsonPath("$.code").isEqualTo("RATE_LIMITED");
    }

    @Test
    void 관리자_웹의_사전_요청은_토큰_없이_허용하고_다른_웹_주소는_막는다() {
        preflight(ADMIN_WEB)
                .expectStatus().isOk()
                .expectHeader().valueEquals("Access-Control-Allow-Origin", ADMIN_WEB);
        preflight("https://evil.example.test").expectStatus().isForbidden();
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

    private WebTestClient.ResponseSpec login(String forwardedFor) {
        return client().post().uri("/api/v1/auth/login").header("X-Forwarded-For", forwardedFor).exchange();
    }

    private WebTestClient.ResponseSpec adminRefresh() {
        return client().post().uri("/api/v1/admin/auth/token/refresh").header("X-Forwarded-For", "203.0.113.30").exchange();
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
