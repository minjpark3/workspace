package com.mjos.content;

import com.fasterxml.jackson.databind.JsonNode;
import com.mjos.ai.AiClient;
import com.mjos.ai.Prompts;
import com.mjos.core.BusinessException;
import com.mjos.core.Domain;
import com.mjos.core.TaskScheduleService;
import com.mjos.core.approval.ApprovalHandler;
import com.mjos.core.approval.ApprovalService;
import org.springframework.context.annotation.Lazy;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

/**
 * 인테리어 꿀팁 릴스·시공 사례, MOLD MOLT 릴스, 유튜브 콘텐츠 공용 파이프라인.
 * 메모 → AI 초안 → 텔레그램 팩트체크 승인 → 편집 일정 등록 → 게시 기록.
 */
@Service
public class ContentService implements ApprovalHandler {

    public static final String ACTION = "CONTENT_FACTCHECK";

    public record Item(long id, String domain, String contentType, String title, String status,
                       OffsetDateTime scheduledAt, String publishedUrl) {}

    private final JdbcClient jdbc;
    private final AiClient ai;
    private final ApprovalService approvals;
    private final TaskScheduleService tasks;

    public ContentService(JdbcClient jdbc, AiClient ai, @Lazy ApprovalService approvals, TaskScheduleService tasks) {
        this.jdbc = jdbc;
        this.ai = ai;
        this.approvals = approvals;
        this.tasks = tasks;
    }

    /** /memo : 현장 한 줄 메모 → 꿀팁 릴스 초안 → 팩트체크 승인 요청 */
    public String tipReelFromMemo(String memo) {
        return draftAndRequest("INTERIOR", "TIP_REEL", memo, Prompts.TIP_REEL, null);
    }

    /** /case : 시공 사례 메모 → 블로그·인스타·릴스·홈페이지 초안 */
    public String caseStudy(String memo) {
        return draftAndRequest("INTERIOR", "CASE_STUDY", memo, Prompts.CASE_STUDY, null);
    }

    private String draftAndRequest(String domain, String type, String memo, String system, Long existingId) {
        long id = existingId != null ? existingId : jdbc.sql("""
                insert into content_items(domain, content_type, source_memo, status) values (?,?,?, 'IDEA') returning id""")
                .params(domain, type, memo).query(Long.class).single();
        if (!ai.enabled()) {
            return "📝 콘텐츠 #" + id + " 아이디어로 저장했습니다. (AI 키가 없어 초안은 생성하지 않았어요)";
        }
        String draft = ai.complete("content:" + type, system, memo, 4000);
        String title = draft.lines().filter(l -> l.startsWith("제목:")).findFirst()
                .map(l -> l.substring(3).trim()).orElse(memo.length() > 40 ? memo.substring(0, 40) : memo);
        jdbc.sql("update content_items set draft=?, title=?, status='FACTCHECK', updated_at=now() where id=?")
                .params(draft, title, id).update();
        approvals.request(Domain.INTERIOR.name().equals(domain) ? Domain.INTERIOR : Domain.CONTENT, ACTION,
                "📝 콘텐츠 #" + id + " 팩트체크\n\n" + draft + "\n\n(단가·전기·소방·법규 표현을 확인해 주세요)",
                Map.of("contentId", id, "memo", memo, "domain", domain, "type", type), Duration.ofDays(7));
        return "📝 콘텐츠 #" + id + " 초안을 만들어 승인 요청을 보냈습니다.";
    }

    // ---- ApprovalHandler ----
    @Override
    public String actionType() {
        return ACTION;
    }

    @Override
    public String execute(JsonNode p) {
        long id = p.path("contentId").asLong();
        jdbc.sql("update content_items set status='APPROVED', updated_at=now() where id=?").param(id).update();
        tasks.upsertForRef(Domain.CONTENT, "CONTENT", id, "콘텐츠 #" + id + " 편집·업로드", null,
                OffsetDateTime.now().plusDays(3), null, 3);
        return "콘텐츠 #" + id + " 승인 — 편집 일정(3일 후)을 등록했습니다. NAS 현장 클립을 매칭해 편집하세요.\n게시 후: /content done " + id + " URL";
    }

    @Override
    public String revise(long approvalId, JsonNode p, String instruction) {
        long id = p.path("contentId").asLong();
        String type = p.path("type").asText();
        String system = "CASE_STUDY".equals(type) ? Prompts.CASE_STUDY : Prompts.TIP_REEL;
        String prev = jdbc.sql("select draft from content_items where id=?").param(id).query(String.class).single();
        String memo = p.path("memo").asText() + "\n\n[이전 초안]\n" + prev + "\n\n[수정 요청]\n" + instruction;
        return draftAndRequest(p.path("domain").asText(), type, memo, system, id);
    }

    @Override
    public void onRejected(JsonNode p) {
        jdbc.sql("update content_items set status='ON_HOLD', updated_at=now() where id=? and status='FACTCHECK'")
                .param(p.path("contentId").asLong()).update();
    }

    // ---- 파이프라인 관리 ----
    public long createIdea(String domain, String type, String title) {
        return jdbc.sql("insert into content_items(domain, content_type, title, status) values (?,?,?,'IDEA') returning id")
                .params(domain.toUpperCase(), type.toUpperCase(), title).query(Long.class).single();
    }

    public String setStatus(long id, String status) {
        String s = status.toUpperCase();
        if (!List.of("IDEA", "FACTCHECK", "APPROVED", "EDITING", "PUBLISHED", "ON_HOLD", "DROPPED").contains(s)) {
            throw new BusinessException("상태값: IDEA / APPROVED / EDITING / PUBLISHED / ON_HOLD / DROPPED");
        }
        if (jdbc.sql("update content_items set status=?, updated_at=now() where id=?").params(s, id).update() == 0) {
            throw new BusinessException("콘텐츠 #" + id + " 없음");
        }
        return "콘텐츠 #" + id + " → " + s;
    }

    public String published(long id, String url) {
        jdbc.sql("update content_items set status='PUBLISHED', published_url=?, updated_at=now() where id=?").params(url, id).update();
        tasks.closeForRef("CONTENT", id, false);
        return "🎉 콘텐츠 #" + id + " 게시 완료 기록";
    }

    /** ffmpeg 전처리 결과(자막·키프레임 메모)로 제목·설명·해시태그·편집 구간 생성 */
    public String videoMetadata(long id, String transcript, String keyframeNotes) {
        String domain = jdbc.sql("select domain from content_items where id=?").param(id).query(String.class).optional()
                .orElseThrow(() -> new BusinessException("콘텐츠 #" + id + " 없음"));
        String out = ai.complete("content:video-meta", Prompts.VIDEO_META.formatted(Prompts.channelTone(domain)),
                "[자막]\n" + transcript + "\n\n[키프레임 메모]\n" + (keyframeNotes == null ? "없음" : keyframeNotes), 4000);
        jdbc.sql("update content_items set draft=?, status='EDITING', updated_at=now() where id=?").params(out, id).update();
        return out;
    }

    public List<Item> pipeline() {
        return jdbc.sql("""
                select id, domain, content_type, title, status, scheduled_at, published_url from content_items
                where status not in ('PUBLISHED','DROPPED') order by domain, id""").query(Item.class).list();
    }

    public Item item(long id) {
        return jdbc.sql("select id, domain, content_type, title, status, scheduled_at, published_url from content_items where id=?")
                .param(id).query(Item.class).optional().orElseThrow(() -> new BusinessException("콘텐츠 #" + id + " 없음"));
    }

    public static String statusLabel(String s) {
        return switch (s) {
            case "IDEA" -> "아이디어";
            case "FACTCHECK" -> "팩트체크";
            case "APPROVED" -> "승인됨";
            case "EDITING" -> "편집 중";
            case "PUBLISHED" -> "게시 완료";
            case "ON_HOLD" -> "보류";
            case "DROPPED" -> "드롭";
            default -> s;
        };
    }

    public long count(String domain, String status) {
        return jdbc.sql("select count(*) from content_items where domain=? and status=?").params(domain, status).query(Long.class).single();
    }

    public String text() {
        var list = pipeline();
        if (list.isEmpty()) return "🎬 진행 중인 콘텐츠 없음\n/memo 현장메모 · /case 시공사례메모 · /content new MOLDMOLT REEL 제목";
        StringBuilder sb = new StringBuilder("🎬 콘텐츠 파이프라인\n");
        String d = "";
        for (Item i : list) {
            if (!i.domain().equals(d)) {
                d = i.domain();
                sb.append("\n[").append(d).append("]\n");
            }
            sb.append("#").append(i.id()).append(" ").append(i.status()).append(" · ")
                    .append(i.title() == null ? "(제목 없음)" : i.title()).append('\n');
        }
        return sb.toString().trim();
    }
}
