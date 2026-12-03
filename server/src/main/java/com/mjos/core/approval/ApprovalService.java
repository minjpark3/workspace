package com.mjos.core.approval;

import com.fasterxml.jackson.databind.JsonNode;
import com.mjos.core.AuditLog;
import com.mjos.core.BusinessException;
import com.mjos.core.Domain;
import com.mjos.core.Json;
import com.mjos.core.Notifier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Human-in-the-Loop 승인 게이트.
 * 상태 전이는 "update ... where status in (...)" 한 문장으로만 일어나므로 버튼을 두 번 눌러도 한 번만 실행된다.
 */
@Service
public class ApprovalService {

    public record Approval(long id, String domain, String actionType, String summary, String payloadJson,
                           String status, String resultMessage, OffsetDateTime requestedAt) {}

    public enum Decision { APPROVE, HOLD, REJECT }

    private final JdbcClient jdbc;
    private final Json json;
    private final Notifier notifier;
    private final AuditLog audit;
    private final Map<String, ApprovalHandler> handlers;
    private final TransactionTemplate tx;

    public ApprovalService(JdbcClient jdbc, Json json, Notifier notifier, AuditLog audit, List<ApprovalHandler> handlers,
                           PlatformTransactionManager txManager) {
        this.tx = new TransactionTemplate(txManager);
        this.jdbc = jdbc;
        this.json = json;
        this.notifier = notifier;
        this.audit = audit;
        this.handlers = handlers.stream().collect(Collectors.toMap(ApprovalHandler::actionType, Function.identity()));
    }

    public long request(Domain domain, String actionType, String summary, Object payload, Duration ttl) {
        if (!handlers.containsKey(actionType)) throw new IllegalArgumentException("핸들러 없음: " + actionType);
        OffsetDateTime expires = ttl == null ? null : OffsetDateTime.now().plus(ttl);
        long id = jdbc.sql("""
                insert into approval_queue(domain, action_type, summary, payload_json, expires_at)
                values (?, ?, ?, cast(? as jsonb), ?) returning id""")
                .params(domain.name(), actionType, summary, json.write(payload), expires)
                .query(Long.class).single();
        notifier.send("🟡 승인 요청 #" + id + " [" + domain.label + "]\n\n" + summary, buttons(id));
        return id;
    }

    public static String label(String actionType) {
        return switch (actionType) {
            case "ORDER_CANCEL" -> "주문 취소";
            case "STOCK_ADJUST" -> "재고 수동 보정";
            case "CONTENT_FACTCHECK" -> "콘텐츠 팩트체크";
            default -> actionType;
        };
    }

    public static List<List<Notifier.Button>> buttons(long id) {
        return List.of(
                List.of(new Notifier.Button("✅ 승인", "ap:" + id + ":A"),
                        new Notifier.Button("✏️ 수정", "ap:" + id + ":E")),
                List.of(new Notifier.Button("⏸ 보류", "ap:" + id + ":H"),
                        new Notifier.Button("❌ 거절", "ap:" + id + ":R")));
    }

    public Approval get(long id) {
        return jdbc.sql("select id, domain, action_type, summary, payload_json::text as payload_json, status, result_message, requested_at from approval_queue where id = ?")
                .param(id).query(Approval.class).optional()
                .orElseThrow(() -> new BusinessException("승인 요청 #" + id + " 없음"));
    }

    public List<Approval> open() {
        return jdbc.sql("select id, domain, action_type, summary, payload_json::text as payload_json, status, result_message, requested_at from approval_queue where status in ('PENDING','ON_HOLD') order by id")
                .query(Approval.class).list();
    }

    public long countOpen(String domain) {
        return jdbc.sql("select count(*) from approval_queue where status in ('PENDING','ON_HOLD') and (cast(? as varchar) is null or domain = ?)")
                .params(domain, domain).query(Long.class).single();
    }

    /** 결과 메시지를 반환 (텔레그램에 그대로 표시). */
    public String decide(long id, Decision decision) {
        Approval a = get(id);
        return switch (decision) {
            case HOLD -> transition(id, "ON_HOLD", List.of("PENDING")) ? "⏸ #" + id + " 보류했습니다. /approvals 에서 다시 결정할 수 있어요." : already(a);
            case REJECT -> {
                if (!transition(id, "REJECTED", List.of("PENDING", "ON_HOLD"))) yield already(a);
                handler(a).onRejected(json.read(a.payloadJson()));
                yield "❌ #" + id + " 거절했습니다.";
            }
            case APPROVE -> approve(a);
        };
    }

    /**
     * 승인 → 실행 → '실행 완료' 기록을 하나의 트랜잭션으로 묶는다.
     *  - 중간에 서버가 죽으면 전부 롤백되어 '대기' 상태로 남는다 (어중간한 '승인됨' 상태가 생기지 않음).
     *  - 실행이 실패하면 작업이 바꾼 데이터까지 모두 되돌리고, 그 뒤 별도로 '실패'만 기록한다.
     *  - 첫 update 가 행 잠금을 잡으므로 버튼을 동시에 두 번 눌러도 두 번째는 기다렸다가 '이미 처리됨'이 된다.
     */
    private String approve(Approval a) {
        try {
            String result = tx.execute(status -> {
                if (!transition(a.id(), "APPROVED", List.of("PENDING", "ON_HOLD"))) return null;
                String r = handler(a).execute(json.read(a.payloadJson()));
                jdbc.sql("update approval_queue set status='EXECUTED', executed_at=now(), result_message=? where id=?")
                        .params(r, a.id()).update();
                return r;
            });
            if (result == null) return already(a);
            return "✅ #" + a.id() + " 실행 완료\n" + result;
        } catch (Exception e) {
            jdbc.sql("update approval_queue set status='FAILED', decided_at=now(), result_message=? where id=? and status in ('PENDING','ON_HOLD')")
                    .params(e.getMessage(), a.id()).update();
            audit.error("approval", "승인 실행 실패 #" + a.id() + " " + a.actionType(), e);
            return "⚠️ #" + a.id() + " 실행 실패 (변경 사항은 모두 되돌렸어요): " + e.getMessage();
        }
    }

    /** [수정] 지시. 지원하는 핸들러면 기존 요청을 닫고 새 요청을 만든다. */
    public String revise(long id, String instruction) {
        Approval a = get(id);
        if (!List.of("PENDING", "ON_HOLD").contains(a.status())) return already(a);
        String result = handler(a).revise(id, json.read(a.payloadJson()), instruction);
        if (result == null) {
            transition(id, "REJECTED", List.of("PENDING", "ON_HOLD"));
            return "이 작업은 수정 기능이 없어 #" + id + "를 거절 처리했습니다. 명령을 다시 보내주세요.";
        }
        jdbc.sql("update approval_queue set status='REJECTED', decided_at=now(), result_message='수정 요청으로 대체됨' where id=? and status in ('PENDING','ON_HOLD')")
                .param(id).update();
        return result;
    }

    private boolean transition(long id, String to, List<String> from) {
        return jdbc.sql("update approval_queue set status=:to, decided_at=now() where id=:id and status in (:from)")
                .param("to", to).param("id", id).param("from", from).update() == 1;
    }

    private ApprovalHandler handler(Approval a) {
        ApprovalHandler h = handlers.get(a.actionType());
        if (h == null) throw new BusinessException("핸들러 없음: " + a.actionType());
        return h;
    }

    private String already(Approval a) {
        return "ℹ️ #" + a.id() + "는 이미 처리됨 (" + get(a.id()).status() + ")";
    }

    @Scheduled(fixedDelay = 3_600_000, initialDelay = 60_000)
    public void expire() {
        int n = jdbc.sql("update approval_queue set status='EXPIRED' where status='PENDING' and expires_at < now()").update();
        if (n > 0) audit.info("approval", n + "건 승인 요청 만료");
    }

    public JsonNode payload(long id) {
        return json.read(get(id).payloadJson());
    }
}
