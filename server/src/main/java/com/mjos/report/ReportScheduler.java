package com.mjos.report;

import com.mjos.config.MjosProperties;
import com.mjos.core.AuditLog;
import com.mjos.core.Notifier;
import com.mjos.interior.InquiryService;
import com.mjos.study.StudyService;
import com.mjos.telegram.TelegramBot;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;

@Component
public class ReportScheduler {

    private final DashboardService dashboard;
    private final StudyService study;
    private final InquiryService inquiries;
    private final Notifier notifier;
    private final TelegramBot bot;
    private final MjosProperties props;
    private final AuditLog audit;

    public ReportScheduler(DashboardService dashboard, StudyService study, InquiryService inquiries, Notifier notifier,
                           TelegramBot bot, MjosProperties props, AuditLog audit) {
        this.dashboard = dashboard;
        this.study = study;
        this.inquiries = inquiries;
        this.notifier = notifier;
        this.bot = bot;
        this.props = props;
        this.audit = audit;
    }

    @Scheduled(cron = "${mjos.schedule.morning-cron}", zone = "${mjos.zone}")
    public void morning() {
        try {
            notifier.send(dashboard.morningReport());
            bot.sendStudyToday();
        } catch (Exception e) {
            audit.error("report", "아침 보고 실패", e);
        }
    }

    @Scheduled(cron = "${mjos.schedule.evening-cron}", zone = "${mjos.zone}")
    public void evening() {
        int logged = study.minutesOn(LocalDate.now(props.zoneId()));
        notifier.send("🌙 오늘 공부 기록: " + logged + "분 / 목표 " + study.dailyGoal() + "분\n"
                + "추가 기록: /study log 과목 분\n오답 등록: /wrong 과목 | 문제 | 메모");
    }

    @Scheduled(cron = "${mjos.schedule.followup-cron}", zone = "${mjos.zone}")
    public void followups() {
        var due = inquiries.followupsDueBy(LocalDate.now(props.zoneId()).plusDays(1).atStartOfDay(props.zoneId()).toOffsetDateTime());
        if (due.isEmpty()) return;
        StringBuilder sb = new StringBuilder("📞 오늘 후속 연락할 문의 " + due.size() + "건\n");
        due.forEach(i -> sb.append('\n').append(inquiries.describe(i)));
        notifier.send(sb.toString());
    }
}
