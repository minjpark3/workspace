package com.mjos.report;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.mjos.config.MjosProperties;
import com.mjos.content.ContentService;
import com.mjos.core.Fmt;
import com.mjos.core.Json;
import com.mjos.core.TaskScheduleService;
import com.mjos.core.approval.ApprovalService;
import com.mjos.interior.InquiryService;
import com.mjos.printing.InventoryService;
import com.mjos.printing.OrderService;
import com.mjos.printing.PrinterService;
import com.mjos.printing.ProfitService;
import com.mjos.study.StudyService;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;

/** 아침 통합 보고 + 자연어 질의용 데이터 스냅샷. */
@Service
public class DashboardService {

    private final MjosProperties props;
    private final TaskScheduleService tasks;
    private final PrinterService printers;
    private final OrderService orders;
    private final InventoryService inventory;
    private final ProfitService profit;
    private final InquiryService inquiries;
    private final ContentService content;
    private final StudyService study;
    private final ApprovalService approvals;
    private final Json json;

    public DashboardService(MjosProperties props, TaskScheduleService tasks, PrinterService printers, OrderService orders,
                            InventoryService inventory, ProfitService profit, InquiryService inquiries,
                            ContentService content, StudyService study, ApprovalService approvals, Json json) {
        this.props = props;
        this.tasks = tasks;
        this.printers = printers;
        this.orders = orders;
        this.inventory = inventory;
        this.profit = profit;
        this.inquiries = inquiries;
        this.content = content;
        this.study = study;
        this.approvals = approvals;
        this.json = json;
    }

    private OffsetDateTime startOf(LocalDate d) {
        return d.atStartOfDay(props.zoneId()).toOffsetDateTime();
    }

    public String morningReport() {
        LocalDate today = LocalDate.now(props.zoneId());
        OffsetDateTime from = startOf(today), to = startOf(today.plusDays(1)), yesterday = startOf(today.minusDays(1));
        DateTimeFormatter hm = DateTimeFormatter.ofPattern("HH:mm");

        StringBuilder sb = new StringBuilder("☀️ 오늘의 MJ OS 현황 (" + today + ")\n\n📅 오늘 주요 일정\n");
        var todays = tasks.openBetween(from, to);
        var overdue = tasks.overdue(from);
        if (todays.isEmpty()) sb.append("- 없음\n");
        todays.forEach(t -> sb.append("- ").append(t.allDay() ? "종일" : t.dueAt().atZoneSameInstant(props.zoneId()).format(hm))
                .append(" ").append(t.title()).append('\n'));
        if (!overdue.isEmpty()) sb.append("⚠️ 지난 마감 ").append(overdue.size()).append("건: ")
                .append(String.join(", ", overdue.stream().limit(3).map(TaskScheduleService.Task::title).toList())).append('\n');

        var month = profit.thisMonth();
        sb.append("\n📦 3D 프린터\n")
                .append("- 가동 현황: ").append(printers.shortLine()).append('\n')
                .append("- 진행 주문: ").append(orders.activeOrders().size()).append("건 (어제 이후 신규 ")
                .append(orders.countCreatedSince(yesterday)).append("건, 대기열 ")
                .append(String.format("%.0f", orders.queueHours())).append("시간)\n")
                .append("- 재고 부족: ").append(inventory.shortageLine()).append('\n')
                .append("- 이번 달 순이익: ").append(Fmt.won(month.net())).append('\n');

        long followups = inquiries.followupsDueBy(to).size();
        sb.append("\n🏢 인테리어 마케팅\n")
                .append("- 신규 문의(어제 이후): ").append(inquiries.countNewSince(yesterday)).append("건 · 오늘 후속 연락 ").append(followups).append("건\n")
                .append("- 팩트체크 승인 대기: ").append(content.count("INTERIOR", "FACTCHECK")).append("개\n");

        sb.append("\n🎬 MOLD MOLT / 유튜브\n")
                .append("- MOLD MOLT 편집 대기: ").append(content.count("MOLDMOLT", "APPROVED") + content.count("MOLDMOLT", "EDITING")).append("개")
                .append(" / 유튜브 편집 중: ").append(content.count("YOUTUBE", "EDITING")).append("개\n");

        int cap = props.study().dailyReviewCap();
        sb.append("\n📚 공부\n")
                .append("- 오늘 목표: ").append(study.dailyGoal()).append("분 / 예정 복습: ")
                .append(Math.min(study.backlog(), cap)).append("개 (상한 ").append(cap).append(")\n");

        long pending = approvals.countOpen(null);
        if (pending > 0) sb.append("\n🟡 승인 대기 ").append(pending).append("건 → /approvals");
        return sb.toString().trim();
    }

    /** AI 비서에게 넘기는 읽기 전용 데이터. */
    public String snapshotJson() {
        LocalDate today = LocalDate.now(props.zoneId());
        ObjectNode root = json.object();
        root.put("now", OffsetDateTime.now(props.zoneId()).toString());

        ArrayNode sched = root.putArray("schedule_next_7_days");
        tasks.openBetween(startOf(today), startOf(today.plusDays(7)))
                .forEach(t -> sched.addObject().put("domain", t.domain()).put("title", t.title()).put("due", t.dueAt().toString()));

        ArrayNode pr = root.putArray("printers");
        printers.all().forEach(p -> pr.addObject().put("code", p.code()).put("status", p.status())
                .put("progress", p.progress()).put("remaining_min", p.remainingMin())
                .put("job", p.currentJob()).put("total_print_hours", p.totalPrintMinutes() / 60));

        ArrayNode or = root.putArray("active_orders");
        orders.activeOrders().forEach(o -> or.addObject().put("id", o.id()).put("status", o.status())
                .put("items", o.itemsText()).put("due", String.valueOf(o.dueDate()))
                .put("eta", String.valueOf(o.estimatedShipDate())).put("sales", o.salesAmount()));

        ArrayNode st = root.putArray("stock");
        inventory.all().forEach(s -> st.addObject().put("code", s.code()).put("name", s.name()).put("unit", s.unit())
                .put("available", s.available()).put("on_hand", s.onHand()).put("safety", s.safetyStock())
                .put("below_safety", s.belowSafety()));

        ObjectNode pf = root.putObject("profit");
        var t = profit.today();
        var m = profit.thisMonth();
        pf.putObject("today").put("orders", t.orders()).put("sales", t.sales()).put("net", t.net());
        pf.putObject("month").put("orders", m.orders()).put("sales", m.sales()).put("net", m.net()).put("net_per_print_hour", m.perPrintHour());

        ArrayNode iq = root.putArray("open_inquiries");
        inquiries.open().forEach(i -> iq.addObject().put("id", i.id()).put("who", InquiryService.label(i))
                .put("status", i.status()).put("region", i.region()).put("budget", i.budget())
                .put("next_followup", String.valueOf(i.nextFollowupAt())));

        ArrayNode ct = root.putArray("content_pipeline");
        content.pipeline().forEach(c -> ct.addObject().put("id", c.id()).put("domain", c.domain())
                .put("type", c.contentType()).put("title", c.title()).put("status", c.status()));

        ObjectNode sd = root.putObject("study");
        sd.put("goal_min_today", study.dailyGoal()).put("logged_min_today", study.minutesOn(today))
                .put("reviews_due", study.backlog()).put("review_cap", props.study().dailyReviewCap());
        ArrayNode subj = sd.putArray("subjects");
        study.subjects().forEach(s -> subj.addObject().put("name", s.name()).put("exam_date", String.valueOf(s.examDate())));

        root.put("pending_approvals", approvals.countOpen(null));
        return json.write(root);
    }
}
