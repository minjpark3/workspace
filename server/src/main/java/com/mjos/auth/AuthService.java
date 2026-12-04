package com.mjos.auth;

import com.mjos.config.MjosProperties;
import com.mjos.core.AuditLog;
import com.mjos.core.BusinessException;
import com.mjos.core.Notifier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 웹앱 로그인 (docs/features/08-login-phone.md).
 *  - 비밀번호는 .env 의 MJOS_PASSWORD 하나. 서버는 켤 때 PBKDF2 해시로만 들고 있는다
 *  - 로그인하면 랜덤 토큰을 쿠키로 주고, DB 에는 토큰의 SHA-256 만 저장. 90일, 쓸 때마다 연장
 *  - 같은 IP 에서 10분 안에 5번 틀리면 10분 잠금
 */
@Service
public class AuthService {

    public static final Duration TTL = Duration.ofDays(90);
    static final int MIN_LENGTH = 12, MAX_FAILS = 5;
    static final Duration FAIL_WINDOW = Duration.ofMinutes(10);

    public record Status(boolean loggedIn, boolean passwordSet, String problem) {}

    public record Session(long id, String device, String ip, OffsetDateTime createdAt, OffsetDateTime lastSeenAt, boolean current) {}

    private record Fails(int count, Instant first) {}

    private final JdbcClient jdbc;
    private final AuditLog audit;
    private final Notifier notifier;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Fails> fails = new ConcurrentHashMap<>();
    private final byte[] salt = new byte[16];
    private final byte[] hash;
    private final String problem;

    public AuthService(MjosProperties props, JdbcClient jdbc, AuditLog audit, Notifier notifier) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.notifier = notifier;
        String pw = props.auth() != null && props.auth().set() ? props.auth().password() : null;
        random.nextBytes(salt);
        if (pw == null) {
            hash = null;
            problem = null;
        } else if (pw.length() < MIN_LENGTH) {
            hash = null;
            problem = "MJOS_PASSWORD 가 너무 짧아요. .env 에서 " + MIN_LENGTH + "자 이상으로 정한 뒤 서버를 다시 켜 주세요";
        } else {
            hash = pbkdf2(pw);
            problem = null;
        }
    }

    /** 비밀번호를 정했는가 (정했으면 같은 컴퓨터 개발 실행에서도 로그인 필요) */
    public boolean passwordSet() {
        return hash != null || problem != null;
    }

    public Status status(String token) {
        return new Status(find(token).isPresent(), passwordSet(), problem);
    }

    /** 맞으면 새 토큰(쿠키 값)을 돌려준다 */
    public String login(String password, String ip, String userAgent) {
        if (problem != null) throw new BusinessException(problem);
        if (hash == null) throw new BusinessException("로그인 비밀번호가 아직 없어요. .env 에 MJOS_PASSWORD 를 정해 주세요");
        Fails f = fails.get(ip);
        if (f != null && f.first().plus(FAIL_WINDOW).isBefore(Instant.now())) {
            fails.remove(ip);
            f = null;
        }
        if (f != null && f.count() >= MAX_FAILS)
            throw new BusinessException("여러 번 틀려서 잠겼어요. " + Math.max(1, Duration.between(Instant.now(), f.first().plus(FAIL_WINDOW)).toMinutes() + 1) + "분 뒤에 다시 해 주세요");
        if (password == null || !MessageDigest.isEqual(hash, pbkdf2(password))) {
            Fails n = fails.merge(ip, new Fails(1, Instant.now()), (a, b) -> new Fails(a.count() + 1, a.first()));
            audit.security("auth", "로그인 실패 " + n.count() + "회: " + ip + " " + device(userAgent));
            int left = MAX_FAILS - n.count();
            throw new BusinessException(left > 0 ? "비밀번호가 달라요 (남은 횟수 " + left + ")" : "여러 번 틀려서 10분 동안 잠겼어요");
        }
        fails.remove(ip);
        byte[] raw = new byte[32];
        random.nextBytes(raw);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        String dev = device(userAgent);
        jdbc.sql("insert into auth_sessions(token_hash, device, ip, expires_at) values (?, ?, ?, ?)")
                .params(sha256(token), dev, ip, OffsetDateTime.now().plus(TTL)).update();
        jdbc.sql("delete from auth_sessions where expires_at < now()").update();
        audit.security("auth", "로그인: " + dev + " " + ip);
        notifier.send("🔐 MJ OS 새 로그인: " + dev + " (" + ip + ")");
        return token;
    }

    /** 유효한 토큰이면 세션 id. 마지막 사용이 1시간 넘었으면 만료일을 90일 뒤로 연장 */
    public Optional<Long> find(String token) {
        if (token == null || token.isBlank() || token.length() > 100) return Optional.empty();
        String h = sha256(token);
        Optional<Long> id = jdbc.sql("select id from auth_sessions where token_hash = ? and expires_at > now()").param(h).query(Long.class).optional();
        id.ifPresent(i -> jdbc.sql("""
                update auth_sessions set last_seen_at = now(), expires_at = ? where id = ? and last_seen_at < now() - interval '1 hour'""")
                .params(OffsetDateTime.now().plus(TTL), i).update());
        return id;
    }

    public void logout(String token) {
        if (token != null) jdbc.sql("delete from auth_sessions where token_hash = ?").param(sha256(token)).update();
    }

    /** 이 기기만 남기고 모두 로그아웃. 지운 수 */
    public int logoutOthers(String token) {
        long me = find(token).orElseThrow(() -> new BusinessException("로그인이 필요해요"));
        int n = jdbc.sql("delete from auth_sessions where id <> ?").param(me).update();
        audit.security("auth", "다른 기기 모두 로그아웃: " + n + "대");
        return n;
    }

    public List<Session> sessions(String token) {
        long me = find(token).orElse(-1L);
        return jdbc.sql("select * from auth_sessions where expires_at > now() order by last_seen_at desc")
                .query((rs, n) -> new Session(rs.getLong("id"), rs.getString("device"), rs.getString("ip"),
                        rs.getObject("created_at", OffsetDateTime.class), rs.getObject("last_seen_at", OffsetDateTime.class),
                        rs.getLong("id") == me)).list();
    }

    // ------------------------------------------------------------ 내부
    private byte[] pbkdf2(String pw) {
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                    .generateSecret(new PBEKeySpec(pw.toCharArray(), salt, 210_000, 256)).getEncoded();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** "iPhone · Safari" 처럼 사람이 알아볼 기기 이름 */
    static String device(String ua) {
        if (ua == null) return "알 수 없는 기기";
        String os = ua.contains("iPhone") ? "iPhone" : ua.contains("iPad") ? "iPad" : ua.contains("Android") ? "Android"
                : ua.contains("Mac OS X") ? "Mac" : ua.contains("Windows") ? "Windows" : ua.contains("Linux") ? "Linux" : "기기";
        String br = ua.contains("Edg/") ? "Edge" : ua.contains("SamsungBrowser") ? "삼성 인터넷" : ua.contains("CriOS") || ua.contains("Chrome/") ? "Chrome"
                : ua.contains("Firefox") || ua.contains("FxiOS") ? "Firefox" : ua.contains("Safari") ? "Safari" : "브라우저";
        return os + " · " + br;
    }
}
