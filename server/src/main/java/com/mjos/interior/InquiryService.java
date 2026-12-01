package com.mjos.interior;

import com.mjos.config.MjosProperties;
import com.mjos.core.BusinessException;
import com.mjos.core.Domain;
import com.mjos.core.Idempotency;
import com.mjos.core.TaskScheduleService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

/** 인테리어 잠재 고객(CRM). */
@Service
public class InquiryService {

    public record NewInquiry(String idempotencyKey, String channel, String contactName, String contact, String company,
                             String businessType, String region, String budget, String message) {}

    public record Inquiry(long id, OffsetDateTime receivedAt, String channel, String contactName, String contact,
                          String company, String businessType, String region, String budget, String message,
                          String status, OffsetDateTime lastContactAt, OffsetDateTime nextFollowupAt, String notes) {}

    public static final List<String> STATUSES = List.of("NEW", "CONTACTED", "CONSULTING", "QUOTED", "WON", "LOST");

    private final JdbcClient jdbc;
    private final Idempotency idempotency;
    private final TaskScheduleService tasks;
    private final MjosProperties props;

    public InquiryService(JdbcClient jdbc, Idempotency idempotency, TaskScheduleService tasks, MjosProperties props) {
        this.jdbc = jdbc;
        this.idempotency = idempotency;
        this.tasks = tasks;
        this.props = props;
    }

    /** 반환: 새로 등록된 id, 중복이면 -1 */
    @Transactional
    public long create(NewInquiry r) {
        if (r.idempotencyKey() != null && !idempotency.claim(r.idempotencyKey(), "inquiry")) return -1;
        long id = jdbc.sql("""
                insert into inquiries(channel, contact_name, contact, company, business_type, region, budget, message, idempotency_key)
                values (?,?,?,?,?,?,?,?,?) returning id""")
                .params(r.channel() == null ? "manual" : r.channel(), r.contactName(), r.contact(), r.company(),
                        r.businessType(), r.region(), r.budget(), r.message(), r.idempotencyKey())
                .query(Long.class).single();
        // 기본 후속 연락: 다음 날 오전 10시
        OffsetDateTime next = LocalDate.now(props.zoneId()).plusDays(1).atTime(10, 0).atZone(props.zoneId()).toOffsetDateTime();
        setFollowup(id, next, null);
        return id;
    }

    @Transactional
    public String setFollowup(long id, OffsetDateTime at, String note) {
        Inquiry i = get(id);
        jdbc.sql("update inquiries set next_followup_at=?, notes=coalesce(notes || E'\\n', '') || coalesce(?, '') where id=?")
                .params(at, note, id).update();
        tasks.upsertForRef(Domain.INTERIOR, "INQUIRY", id, "후속 연락: " + label(i), i.contact(), at, null, 2);
        return "📞 문의 #" + id + " 후속 연락 " + at.toLocalDate() + " " + at.toLocalTime() + " 등록 (캘린더 반영)";
    }

    @Transactional
    public String setStatus(long id, String status, String note) {
        String s = status.toUpperCase();
        if (!STATUSES.contains(s)) throw new BusinessException("상태값: " + String.join(" / ", STATUSES));
        jdbc.sql("""
                update inquiries set status=?, last_contact_at=now(),
                  notes = coalesce(notes || E'\\n', '') || coalesce(?, '') where id=?""").params(s, note, id).update();
        if (s.equals("WON") || s.equals("LOST")) tasks.closeForRef("INQUIRY", id, false);
        return "문의 #" + id + " → " + statusLabel(s);
    }

    public Inquiry get(long id) {
        return jdbc.sql("select * from inquiries where id=?").param(id).query(Inquiry.class).optional()
                .orElseThrow(() -> new BusinessException("문의 #" + id + " 없음"));
    }

    public List<Inquiry> open() {
        return jdbc.sql("select * from inquiries where status not in ('WON','LOST') order by coalesce(next_followup_at, received_at)")
                .query(Inquiry.class).list();
    }

    public List<Inquiry> followupsDueBy(OffsetDateTime until) {
        return jdbc.sql("select * from inquiries where status not in ('WON','LOST') and next_followup_at <= ? order by next_followup_at")
                .param(until).query(Inquiry.class).list();
    }

    public long countNewSince(OffsetDateTime since) {
        return jdbc.sql("select count(*) from inquiries where received_at >= ?").param(since).query(Long.class).single();
    }

    public static String statusLabel(String s) {
        return switch (s) {
            case "NEW" -> "신규";
            case "CONTACTED" -> "연락함";
            case "CONSULTING" -> "상담 중";
            case "QUOTED" -> "견적";
            case "WON" -> "계약";
            case "LOST" -> "무산";
            default -> s;
        };
    }

    public static String label(Inquiry i) {
        StringBuilder sb = new StringBuilder();
        if (i.company() != null) sb.append(i.company()).append(' ');
        if (i.contactName() != null) sb.append(i.contactName()).append(' ');
        if (i.businessType() != null) sb.append('(').append(i.businessType()).append(')');
        return sb.isEmpty() ? "문의 #" + i.id() : sb.toString().trim();
    }

    public String describe(Inquiry i) {
        return "#" + i.id() + " [" + statusLabel(i.status()) + "] " + label(i)
                + (i.region() != null ? " · " + i.region() : "")
                + (i.budget() != null ? " · 예산 " + i.budget() : "")
                + (i.contact() != null ? "\n   ☎ " + i.contact() : "")
                + (i.nextFollowupAt() != null ? "\n   다음 연락 " + i.nextFollowupAt().atZoneSameInstant(props.zoneId()).toLocalDate() : "")
                + (i.message() != null ? "\n   " + (i.message().length() > 80 ? i.message().substring(0, 80) + "…" : i.message()) : "");
    }

    public String text() {
        var list = open();
        if (list.isEmpty()) return "🏢 진행 중인 문의 없음\n수동 등록: /lead new 업체명 | 연락처 | 업종 | 지역 | 예산 | 메모";
        StringBuilder sb = new StringBuilder("🏢 진행 중인 문의 " + list.size() + "건\n");
        list.forEach(i -> sb.append('\n').append(describe(i)));
        return sb.toString();
    }
}
