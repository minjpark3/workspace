package com.mjos.config;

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

/** /api/** 는 X-API-Key 헤더가 맞아야만 통과. 키가 설정되지 않았으면 전부 차단(안전 기본값). */
@Component
public class ApiKeyFilter extends OncePerRequestFilter {

    private final MjosProperties props;
    private final AuditLog audit;
    private final boolean devConsole;

    public ApiKeyFilter(MjosProperties props, AuditLog audit,
                        @org.springframework.beans.factory.annotation.Value("${mjos.dev-console:false}") boolean devConsole) {
        this.props = props;
        this.audit = audit;
        this.devConsole = devConsole;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/api/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        // 로컬 개발 실행(LocalDevApplication)에서 같은 컴퓨터의 요청은 키 없이 허용
        if (devConsole && isLoopback(req.getRemoteAddr())) {
            chain.doFilter(req, res);
            return;
        }
        String expected = props.api() == null ? null : props.api().key();
        String given = req.getHeader("X-API-Key");
        if (expected == null || expected.isBlank() || given == null
                || !MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), given.getBytes(StandardCharsets.UTF_8))) {
            audit.security("api", "API 키 불일치: " + req.getMethod() + " " + req.getRequestURI() + " from " + req.getRemoteAddr());
            res.sendError(HttpServletResponse.SC_UNAUTHORIZED, "invalid api key");
            return;
        }
        chain.doFilter(req, res);
    }

    private static boolean isLoopback(String addr) {
        return "127.0.0.1".equals(addr) || "0:0:0:0:0:0:0:1".equals(addr) || "::1".equals(addr);
    }
}
