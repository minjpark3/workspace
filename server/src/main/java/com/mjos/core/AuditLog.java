package com.mjos.core;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.io.PrintWriter;
import java.io.StringWriter;

@Component
public class AuditLog {

    private static final Logger log = LoggerFactory.getLogger(AuditLog.class);
    private final JdbcClient jdbc;

    public AuditLog(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void info(String source, String message) {
        write(source, "INFO", message, null, null);
    }

    public void warn(String source, String message) {
        write(source, "WARN", message, null, null);
    }

    public void security(String source, String message) {
        write(source, "SECURITY", message, null, null);
    }

    public void error(String source, String message, Throwable t) {
        write(source, "ERROR", message, t == null ? null : stack(t), null);
    }

    public void write(String source, String level, String message, String detail, String idempotencyKey) {
        if ("ERROR".equals(level)) log.error("[{}] {}", source, message);
        else log.info("[{}] {} {}", level, source, message);
        try {
            jdbc.sql("insert into audit_error_logs(source, level, message, detail, idempotency_key) values (?,?,?,?,?)")
                    .params(source, level, message, detail, idempotencyKey)
                    .update();
        } catch (Exception e) {
            log.error("audit 기록 실패", e);
        }
    }

    private static String stack(Throwable t) {
        StringWriter sw = new StringWriter();
        t.printStackTrace(new PrintWriter(sw));
        String s = sw.toString();
        return s.length() > 4000 ? s.substring(0, 4000) : s;
    }
}
