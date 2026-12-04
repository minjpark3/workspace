package com.mjos.auth;

import com.mjos.core.BusinessException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 로그인 API (웹앱용)
 *  GET  /api/auth/me              로그인 상태 (로그인 없이 열림)
 *  POST /api/auth/login           {"password": "…"} → 쿠키 mjos_session (로그인 없이 열림)
 *  POST /api/auth/logout          이 기기 로그아웃
 *  GET  /api/auth/sessions        로그인된 기기 목록
 *  POST /api/auth/logout-others   이 기기만 남기고 모두 로그아웃
 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    public static final String COOKIE = "mjos_session";

    public record Login(String password) {}

    private final AuthService auth;

    public AuthController(AuthService auth) {
        this.auth = auth;
    }

    @GetMapping("/me")
    public AuthService.Status me(HttpServletRequest req) {
        return auth.status(token(req));
    }

    @PostMapping("/login")
    public AuthService.Status login(@RequestBody Login in, HttpServletRequest req, HttpServletResponse res) {
        if (!"1".equals(req.getHeader("X-MJOS"))) throw new BusinessException("앱 화면에서 로그인해 주세요");
        String t = auth.login(in.password(), req.getRemoteAddr(), req.getHeader("User-Agent"));
        res.addHeader(HttpHeaders.SET_COOKIE, cookie(req, t, AuthService.TTL.toSeconds()));
        return auth.status(t);
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(HttpServletRequest req, HttpServletResponse res) {
        auth.logout(token(req));
        res.addHeader(HttpHeaders.SET_COOKIE, cookie(req, "", 0));
    }

    @GetMapping("/sessions")
    public List<AuthService.Session> sessions(HttpServletRequest req) {
        return auth.sessions(token(req));
    }

    @PostMapping("/logout-others")
    public Map<String, Integer> logoutOthers(HttpServletRequest req) {
        return Map.of("removed", auth.logoutOthers(token(req)));
    }

    public static String token(HttpServletRequest req) {
        if (req.getCookies() == null) return null;
        for (var c : req.getCookies()) if (COOKIE.equals(c.getName())) return c.getValue();
        return null;
    }

    /** 자바스크립트가 못 읽고(HttpOnly), 다른 사이트에서 보낸 요청에는 안 붙음(SameSite=Lax). https 면 Secure */
    private static String cookie(HttpServletRequest req, String value, long maxAge) {
        boolean https = req.isSecure() || "https".equalsIgnoreCase(req.getHeader("X-Forwarded-Proto"));
        return ResponseCookie.from(COOKIE, value).path("/").httpOnly(true).sameSite("Lax").secure(https).maxAge(maxAge).build().toString();
    }
}
