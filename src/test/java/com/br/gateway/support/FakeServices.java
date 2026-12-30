package com.br.gateway.support;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;

import org.springframework.test.context.DynamicPropertyRegistry;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * 테스트용 가짜 서비스. 서비스마다 빈 포트에 작은 HTTP 서버를 띄우고, 받은 요청을 응답 헤더로 되돌려 준다.
 * X-Fake-Service: 받은 서비스 이름, X-Fake-Method, X-Fake-Path: 받은 메서드와 경로,
 * X-Fake-Seen-Trace-Id: gateway가 넘겨준 X-Trace-Id, X-Fake-Seen-X-User-Id 같은 X-Fake-Seen-<헤더>: gateway가 넘겨준 사용자 헤더.
 * 요청 헤더 X-Test-Status로 응답 상태를, X-Test-Delay-Ms로 응답 지연을 정할 수 있다.
 */
public final class FakeServices implements AutoCloseable {

    private static final String[] SEEN_HEADERS = {
            "X-User-Id", "X-User-Role", "X-Session-Id", "X-Signup-Id", "X-Device-Id", "X-Service-Token"};

    private final Map<String, HttpServer> servers = new LinkedHashMap<>();
    private final Map<String, String> urls = new LinkedHashMap<>();

    public static FakeServices start(String... names) {
        FakeServices services = new FakeServices();
        for (String name : names) {
            services.startOne(name);
        }
        return services;
    }

    /** 이 서비스는 꺼진 것으로 만든다. 아무도 듣지 않는 포트를 가리키게 한다. */
    public FakeServices down(String name) {
        HttpServer server = servers.remove(name);
        if (server != null) {
            server.stop(0);
        }
        urls.put(name, "http://localhost:" + unusedPort());
        return this;
    }

    /** application.yaml의 USER_URL 같은 자리표시자에 가짜 서비스 주소를 넣는다. */
    public void register(DynamicPropertyRegistry registry) {
        urls.forEach((name, url) -> registry.add(name.toUpperCase(Locale.ROOT) + "_URL", () -> url));
        // /ws 라우트 주소. HTTP 테스트에서는 부르지 않지만 설정에 값이 있어야 gateway가 뜬다.
        registry.add("NOTIFICATION_WS_URL", () -> "ws://localhost:" + unusedPort());
    }

    @Override
    public void close() {
        servers.values().forEach(server -> server.stop(0));
        servers.clear();
    }

    private void startOne(String name) {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.createContext("/", exchange -> respond(name, exchange));
            server.setExecutor(Executors.newCachedThreadPool());
            server.start();
            servers.put(name, server);
            urls.put(name, "http://localhost:" + server.getAddress().getPort());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void respond(String name, HttpExchange exchange) throws IOException {
        try (exchange) {
            exchange.getRequestBody().readAllBytes();

            String delay = exchange.getRequestHeaders().getFirst("X-Test-Delay-Ms");
            if (delay != null) {
                try {
                    Thread.sleep(Long.parseLong(delay));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            String statusHeader = exchange.getRequestHeaders().getFirst("X-Test-Status");
            int status = statusHeader == null ? 200 : Integer.parseInt(statusHeader);

            var headers = exchange.getResponseHeaders();
            headers.set("Content-Type", "application/json");
            headers.set("X-Fake-Service", name);
            headers.set("X-Fake-Method", exchange.getRequestMethod());
            headers.set("X-Fake-Path", exchange.getRequestURI().getRawPath());
            String traceId = exchange.getRequestHeaders().getFirst("X-Trace-Id");
            if (traceId != null) {
                headers.set("X-Fake-Seen-Trace-Id", traceId);
            }
            for (String seen : SEEN_HEADERS) {
                String value = exchange.getRequestHeaders().getFirst(seen);
                if (value != null) {
                    headers.set("X-Fake-Seen-" + seen, value);
                }
            }
            // 서비스가 자기 traceId를 실어 보내는 경우. gateway가 자기 값으로 덮어써야 한다.
            headers.set("X-Trace-Id", "from-" + name);

            byte[] body = ("{\"code\":\"FROM_" + name.toUpperCase(Locale.ROOT) + "\"}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        }
    }

    public static int unusedPort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
