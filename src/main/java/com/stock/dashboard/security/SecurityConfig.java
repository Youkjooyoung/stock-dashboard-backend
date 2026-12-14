package com.stock.dashboard.security;

import java.io.IOException;
import java.util.List;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import com.stock.dashboard.config.GlobalExceptionHandler;

import lombok.RequiredArgsConstructor;

/** CORS 와 URL 별 접근 권한 설정. 목록에 없는 API 는 모두 로그인이 필요하다. */
@Configuration
@EnableWebSecurity
@RequiredArgsConstructor
public class SecurityConfig {

    private final JwtAuthFilter jwtAuthFilter;

    // 운영 사이트. 개발용 localhost 는 app.cors.dev-origins(환경변수 APP_CORS_DEV_ORIGINS)로 그 서버에서만 더한다.
    // 운영에 localhost 를 열어 두면 사용자 PC 의 다른 로컬 페이지가 credentials 를 실어 운영 API 를 부를 수 있었다.
    private static final List<String> SITE_ORIGINS = List.of(
        "https://jyyouk.shop",
        "https://api.jyyouk.shop",
        "https://jyyouk.store",
        "https://api.jyyouk.store"
    );
    @Value("${app.cors.dev-origins:}")
    private List<String> devOrigins;

    /** CORS 와 WebSocketConfig 가 함께 쓰는 허용 origin: 운영 사이트 + 설정한 개발 origin. */
    public static List<String> allowedOrigins(List<String> devOrigins) {
        return java.util.stream.Stream.concat(SITE_ORIGINS.stream(), devOrigins.stream().map(String::trim).filter(s -> !s.isEmpty())).toList();
    }

    private static final List<String> ALLOWED_METHODS = List.of(
        "GET", "POST", "PUT", "DELETE", "OPTIONS"
    );

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(allowedOrigins(devOrigins));
        config.setAllowedMethods(ALLOWED_METHODS);
        config.setAllowedHeaders(List.of("*"));
        config.setAllowCredentials(true);
        config.setMaxAge(3600L);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return source;
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
            .cors(cors -> cors.configurationSource(corsConfigurationSource()))
            .csrf(csrf -> csrf.disable())
            .authorizeHttpRequests(auth -> auth
                // 413·405·415 처럼 컨트롤러 전에 난 오류는 /error 로 다시 디스패치된다. 이것까지 막으면 모두 403 이 됐다.
                .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                .requestMatchers(
                    "/api/auth/login",
                    "/api/auth/signup",
                    "/api/auth/refresh",
                    // 쿠키(SameSite=Strict)만으로 처리한다. 액세스 토큰이 만료된 뒤 로그아웃하면 403 이 나서 리프레시 토큰이 7일 남았다.
                    "/api/auth/logout",
                    "/api/auth/check-email",
                    "/api/auth/certify",
                    "/api/auth/resend-verify",
                    "/api/auth/verify-email",
                    "/api/auth/forgot-password",
                    "/api/auth/reset-password",
                    "/api/auth/recover-account",
                    "/api/auth/check-deleted",
                    "/api/auth/kakao/**",
                    "/api/auth/google/**",
                    "/api/auth/naver/**",
                    // 소셜 첫 가입(가입 토큰 + 본인인증). 아직 계정이 없어 로그인할 수 없다.
                    "/api/auth/social/signup",
                    "/api/news/**",
                    "/ws/**",
                    "/actuator/health"
                ).permitAll()
                // 공지는 로그인 없이도 보는 화면(공지사항 메뉴)이다.
                .requestMatchers(HttpMethod.GET, "/api/notices").permitAll()
                .requestMatchers(HttpMethod.GET,
                    "/api/stock/prices",
                    "/api/stock/prices/*",
                    "/api/stock/prices/*/range",
                    "/api/stock/signals"
                ).permitAll()
                .requestMatchers("/api/admin/**").hasRole("ADMIN")
                .requestMatchers(
                    "/api/stock/collect/**",
                    "/api/stock/prices/*/collect",
                    "/actuator/**"
                ).hasRole("ADMIN")
                .anyRequest().authenticated()
            )
            // 로그인이 없거나 토큰이 무효·만료면 401, 권한이 모자라면 403. 둘 다 {"message"} 로 이유를 준다.
            // 기본값은 모두 message 없는 403 이라, 프론트가 만료된 토큰을 갱신하지 못하고 이유도 보여 주지 못했다(프론트는 401 에 갱신한다).
            .exceptionHandling(e -> e
                .authenticationEntryPoint((req, res, ex) -> writeMessage(res, HttpStatus.UNAUTHORIZED,
                        "expired".equals(req.getAttribute(JwtAuthFilter.TOKEN_ERROR_ATTR))
                                ? "로그인이 만료되었습니다. 다시 로그인해 주십시오."
                                : GlobalExceptionHandler.messageFor(HttpStatus.UNAUTHORIZED)))
                .accessDeniedHandler((req, res, ex) -> writeMessage(res, HttpStatus.FORBIDDEN,
                        GlobalExceptionHandler.messageFor(HttpStatus.FORBIDDEN))))
            .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }

    // 문구는 이 클래스·GlobalExceptionHandler 의 상수라 따옴표·역슬래시가 없다.
    private static void writeMessage(HttpServletResponse res, HttpStatus status, String message) throws IOException {
        res.setStatus(status.value());
        res.setContentType("application/json;charset=UTF-8");
        res.getWriter().write("{\"message\":\"" + message + "\"}");
    }
}
