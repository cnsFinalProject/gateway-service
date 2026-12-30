package com.br.gateway.auth;

import java.time.Duration;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.reactive.CorsConfigurationSource;
import org.springframework.web.cors.reactive.UrlBasedCorsConfigurationSource;

/**
 * 브라우저에서 부르는 곳은 관리자 웹 하나뿐이라 그 주소만 허용한다. 앱은 CORS가 필요 없다 (gateway 준비 문서 6장).
 * 관리자 웹 주소(ADMIN_WEB_ORIGIN)는 미정이고, 비어 있으면 어떤 웹 주소도 허용하지 않는다.
 * 토큰은 Authorization 헤더로 보내므로 쿠키는 허용하지 않는다 (가안).
 */
@Configuration
class CorsConfig {

    @Bean
    CorsConfigurationSource corsConfigurationSource(@Value("${ADMIN_WEB_ORIGIN:}") String adminWebOrigin) {
        CorsConfiguration admin = new CorsConfiguration();
        admin.setAllowedOrigins(adminWebOrigin.isBlank() ? List.of() : List.of(adminWebOrigin));
        admin.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE"));
        admin.setAllowedHeaders(List.of("Authorization", "Content-Type"));
        admin.setExposedHeaders(List.of("X-Trace-Id"));
        admin.setMaxAge(Duration.ofHours(1));
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/v1/admin/**", admin);
        return source;
    }
}
