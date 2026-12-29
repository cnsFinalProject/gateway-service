package com.br.gateway.limit;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetSocketAddress;

import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;

class RateLimitGatewayFilterFactoryTest {

    private static final InetSocketAddress REMOTE = new InetSocketAddress("192.0.2.1", 8080);

    @Test
    void 전달_헤더가_없으면_연결_IP를_쓴다() {
        var request = MockServerHttpRequest.get("/").remoteAddress(REMOTE).build();

        assertThat(RateLimitGatewayFilterFactory.clientIp(MockServerWebExchange.from(request)))
                .isEqualTo("192.0.2.1");
    }

    @Test
    void 전달_헤더가_여러_줄이면_모두_무시하고_연결_IP를_쓴다() {
        var request = MockServerHttpRequest.get("/").remoteAddress(REMOTE)
                .header("X-Forwarded-For", "198.51.100.1", "203.0.113.7").build();

        assertThat(RateLimitGatewayFilterFactory.clientIp(MockServerWebExchange.from(request)))
                .isEqualTo("192.0.2.1");
    }

    @Test
    void 미해석_주소는_호스트_문자열로_센다() {
        var request = MockServerHttpRequest.get("/")
                .remoteAddress(InetSocketAddress.createUnresolved("client.example.test", 8080)).build();

        assertThat(RateLimitGatewayFilterFactory.clientIp(MockServerWebExchange.from(request)))
                .isEqualTo("client.example.test");
    }

    @Test
    void 전달_헤더와_연결_주소가_모두_없으면_unknown으로_센다() {
        var request = MockServerHttpRequest.get("/").build();

        assertThat(RateLimitGatewayFilterFactory.clientIp(MockServerWebExchange.from(request)))
                .isEqualTo("unknown");
    }
}
