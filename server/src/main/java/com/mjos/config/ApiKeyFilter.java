package com.mjos.config;

import com.mjos.auth.AuthController;
import com.mjos.auth.AuthService;
import com.mjos.core.AuditLog;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * /api/** 는 아래 중 하나여야 통과 (docs/features/08-login-phone.md)
 *  1) X-API-Key 헤더가 맞음 (n8n 등 도구)
 *  2) 로그인 쿠키가 유효함 (웹앱). 바꾸는 요청(POST·PUT·DELETE)은 X-MJOS 헤더도 있어야 함 — 다른 사이트의 몰래 요청 차단
 *  3) 로컬 개발 실행 + 같은 컴퓨터 + 로그인 비밀번호를 아직 안 정함
 * 로그인 화면용 /api/auth/me, /api/auth/login 은 그대로 열림.
 */
@Component
public class ApiKeyFilter extends OncePerRequestFilter {

    private final MjosProperties props;
    private final AuditLog audit;
    private final boolean devConsole;
    private final AuthService auth;

    public ApiKeyFilter(MjosProperties props, AuditLog audit, AuthService auth,
                        @org.springframework.beans.factory.annotation.Value("${mjos.dev-console:false}") boolean devConsole) {
        this.props = props;
        this.audit = audit;
        this.devConsole = devConsole;
        this.auth = auth;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String u = request.getRequestURI();
        return !u.startsWith("/api/") || u.equals("/api/auth/me") || u.equals("/api/auth/login");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        String expected = props.api() == null ? null : props.api().key();
        String given = req.getHeader("X-API-Key");
        if (given != null) {
            if (expected != null && !expected.isBlank()
                    && MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), given.getBytes(StandardCharsets.UTF_8))) {
                chain.doFilter(req, res);
                return;
            }
            audit.security("api", "API 키 불일치: " + req.getMethod() + " " + req.getRequestURI() + " from " + req.getRemoteAddr());
            deny(res, HttpServletResponse.SC_UNAUTHORIZED, "API 키가 맞지 않아요");
            return;
        }
        if (auth.find(AuthController.token(req)).isPresent()) {
            boolean read = req.getMethod().equals("GET") || req.getMethod().equals("HEAD");
            if (!read && !"1".equals(req.getHeader("X-MJOS"))) {
                audit.security("auth", "X-MJOS 헤더 없는 요청 차단: " + req.getMethod() + " " + req.getRequestURI() + " from " + req.getRemoteAddr());
                deny(res, HttpServletResponse.SC_FORBIDDEN, "앱 화면에서만 바꿀 수 있어요");
                return;
            }
            chain.doFilter(req, res);
            return;
        }
        // 로컬 개발 실행(LocalDevApplication)에서 같은 컴퓨터의 요청은, 로그인 비밀번호를 안 정했을 때만 그냥 허용
        if (devConsole && !auth.passwordSet() && isLoopback(req.getRemoteAddr())) {
            chain.doFilter(req, res);
            return;
        }
        deny(res, HttpServletResponse.SC_UNAUTHORIZED, "로그인이 필요해요");
    }

    private static void deny(HttpServletResponse res, int status, String detail) throws IOException {
        res.setStatus(status);
        res.setContentType("application/problem+json;charset=UTF-8");
        res.getWriter().write("{\"status\":" + status + ",\"detail\":\"" + detail + "\"}");
    }

    private static boolean isLoopback(String addr) {
        return "127.0.0.1".equals(addr) || "0:0:0:0:0:0:0:1".equals(addr) || "::1".equals(addr);
    }
}
