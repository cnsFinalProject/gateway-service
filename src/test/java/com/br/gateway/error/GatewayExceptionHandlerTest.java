package com.br.gateway.error;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.ConnectException;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ResponseStatusException;

import com.br.common.error.CommonErrorCode;

/** Docker 없이 도는 단위 테스트: 오류 본문 모양과 예외 분류만 본다. */
class GatewayExceptionHandlerTest {

    @Test
    void 오류_본문은_명세_Error_모양이고_details가_그대로_들어간다() {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/v1/me/contracts"));

        GatewayExceptionHandler.write(exchange, CommonErrorCode.ONBOARDING_INCOMPLETE, Map.of("nextStep", "ACCOUNT")).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(CommonErrorCode.ONBOARDING_INCOMPLETE.status());
        assertThat(exchange.getResponse().getBodyAsString().block()).isEqualTo(
                "{\"code\":\"ONBOARDING_INCOMPLETE\",\"message\":\"" + CommonErrorCode.ONBOARDING_INCOMPLETE.message()
                        + "\",\"fieldErrors\":[],\"details\":{\"nextStep\":\"ACCOUNT\"},\"traceId\":null}");
    }

    @Test
    void 예외_분류() {
        assertThat(GatewayExceptionHandler.classify(new ResponseStatusException(HttpStatus.METHOD_NOT_ALLOWED)))
                .isEqualTo(CommonErrorCode.NOT_FOUND);
        assertThat(GatewayExceptionHandler.classify(new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT)))
                .isEqualTo(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        assertThat(GatewayExceptionHandler.classify(new RuntimeException(new ConnectException())))
                .isEqualTo(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        assertThat(GatewayExceptionHandler.classify(new ResponseStatusException(HttpStatus.CONFLICT)))
                .isEqualTo(CommonErrorCode.INTERNAL_ERROR);
    }
}
