package com.mjos.core;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** n8n Error Workflow 등 외부에서 텔레그램 알림 + 감사 로그를 남길 때 사용. */
@RestController
public class NotifyController {

    public record NotifyReq(String source, String level, String message) {}

    private final Notifier notifier;
    private final AuditLog audit;

    public NotifyController(Notifier notifier, AuditLog audit) {
        this.notifier = notifier;
        this.audit = audit;
    }

    @PostMapping("/api/notify")
    public String notify(@RequestBody NotifyReq req) {
        String level = req.level() == null ? "ERROR" : req.level().toUpperCase();
        audit.write(req.source() == null ? "external" : req.source(), level, req.message(), null, null);
        notifier.send(("ERROR".equals(level) ? "🚨 " : "ℹ️ ") + "[" + req.source() + "] " + req.message());
        return "ok";
    }
}
