package com.stock.dashboard.security;

import java.io.IOException;
import java.util.List;

import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import com.stock.dashboard.dao.UserDao;
import com.stock.dashboard.dto.UserDto;

import io.jsonwebtoken.Claims;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;

/** 요청마다 Authorization: Bearer 액세스 토큰을 검사해, 유효하면 로그인 사용자(이메일·권한)로 등록한다. */
@Component
@RequiredArgsConstructor
public class JwtAuthFilter extends OncePerRequestFilter {

    /** 토큰이 있었지만 쓸 수 없을 때 이유("expired" 또는 "invalid"). SecurityConfig 의 401 응답이 문구를 고르는 데 쓴다. */
    public static final String TOKEN_ERROR_ATTR = "jwtTokenError";

    private final JwtUtil jwtUtil;
    private final UserDao userDao;

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    @NonNull FilterChain filterChain) throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        if (header != null && header.startsWith("Bearer ")) {
            String token = header.substring(7);
            Claims claims = jwtUtil.parseAccess(token);
            if (claims != null) {
                String email = claims.getSubject();
                String role  = claims.get("role", String.class);
                // 관리자 토큰은 DB 의 현재 권한을 따른다. 권한 회수·탈퇴 뒤에도 남은 토큰(최대 1시간)으로 관리자 API 를 쓰던 문제.
                // 일반 사용자 요청은 DB 를 보지 않는다(요청마다 조회하는 비용 대신 토큰 만료에 맡긴다).
                if ("ADMIN".equals(role)) {
                    UserDto user = userDao.findByEmail(email);
                    if (user == null) {
                        filterChain.doFilter(request, response);
                        return;
                    }
                    role = user.getRole();
                }
                List<SimpleGrantedAuthority> authorities = role != null
                    ? List.of(new SimpleGrantedAuthority("ROLE_" + role))
                    : List.of();
                UsernamePasswordAuthenticationToken auth =
                    new UsernamePasswordAuthenticationToken(email, null, authorities);
                SecurityContextHolder.getContext().setAuthentication(auth);
            } else {
                request.setAttribute(TOKEN_ERROR_ATTR, jwtUtil.isExpiredAccess(token) ? "expired" : "invalid");
            }
        }
        filterChain.doFilter(request, response);
    }
}
