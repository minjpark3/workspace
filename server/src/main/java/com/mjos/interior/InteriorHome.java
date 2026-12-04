package com.mjos.interior;

import com.mjos.calendar.CalEvent;
import com.mjos.calendar.CalendarProvider;
import com.mjos.config.MjosProperties;
import com.mjos.core.home.*;
import com.mjos.core.home.Task.Action;
import com.mjos.core.home.Task.Urgency;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

/**
 * 인테리어가 홈에 내는 할 일·일정 (docs/features/03-interior.md).
 *  빨강: 확인 일정이 오늘·지남 / 주황: 받은 지 하루 넘게 미연락 / 보통: 오늘 들어온 새 문의
 *  홈페이지가 꺼져 있으면 "문의 확인 안 됨" 한 줄만 낸다.
 */
@Component
public class InteriorHome implements HomeProvider, CalendarProvider {

    private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("H:mm");

    private final InquiryService inquiries;
    private final MjosProperties props;
    private final SiteClient site;

    public InteriorHome(InquiryService inquiries, MjosProperties props, SiteClient site) {
        this.inquiries = inquiries;
        this.props = props;
        this.site = site;
    }

    private LocalDate today() {
        return LocalDate.now(props.zoneId());
    }

    private LocalDate day(OffsetDateTime t) {
        return t.atZoneSameInstant(props.zoneId()).toLocalDate();
    }

    @Override
    public List<Task> tasks() {
        if (!site.configured()) return List.of();   // 아직 연결 전이면 홈을 어지럽히지 않는다
        InquiryService.Inbox box = inquiries.inbox();
        if (!box.connected()) {
            return List.of(new Task(Area.INTERIOR, Urgency.NORMAL, "홈페이지 문의를 읽지 못함", box.error(), List.of(), "interior"));
        }
        List<Task> out = new ArrayList<>();
        for (InquiryService.Inquiry q : box.open()) {
            long days = q.receivedAt() == null ? 0 : ChronoUnit.DAYS.between(day(q.receivedAt()), today());
            boolean checkDue = q.checkAt() != null && !day(q.checkAt()).isAfter(today());
            Urgency u = checkDue ? Urgency.RED : days >= 1 ? Urgency.ORANGE : Urgency.NORMAL;
            String who = q.company() == null || q.company().isBlank() ? q.name() : q.company();
            String detail = String.join(" · ", nonBlank(q.spaceType(), q.size() == null ? null : q.size() + "㎡",
                    days == 0 ? "오늘 받음" : days + "일 전 받음",
                    q.checkAt() == null ? null : "확인 " + (checkDue && day(q.checkAt()).isBefore(today()) ? "지남 " : "") + HM.format(q.checkAt().atZoneSameInstant(props.zoneId()))));
            out.add(new Task(Area.INTERIOR, u, who + (checkDue ? " 확인 일정" : " 문의"), detail,
                    List.of(new Action("전화", "tel", q.phone()), new Action("연락 완료", "inq.contacted", String.valueOf(q.id()))),
                    "interior"));
        }
        return out;
    }

    @Override
    public List<CalEvent> events(LocalDate from, LocalDate to) {
        if (!site.configured()) return List.of();
        InquiryService.Inbox box = inquiries.inbox();
        List<CalEvent> out = new ArrayList<>();
        if (box.connected()) {
            for (InquiryService.Inquiry q : box.open())
                if (q.checkAt() != null) out.add(check(q.id(), (q.company() == null || q.company().isBlank() ? q.name() : q.company()) + " 확인·연락", q.checkAt()));
        } else {
            inquiries.checks().forEach((id, at) -> out.add(check(id, "문의 #" + id + " 확인·연락", at)));
        }
        return out.stream().filter(e -> e.overlaps(from, to, props.zoneId())).toList();
    }

    private CalEvent check(long quoteId, String title, OffsetDateTime at) {
        OffsetDateTime s = at.atZoneSameInstant(props.zoneId()).toOffsetDateTime();
        return CalEvent.timed("in-check-" + quoteId, Area.INTERIOR, title, "", s, s.plusMinutes(30), "interior", "interior", false);
    }

    private static List<String> nonBlank(String... parts) {
        List<String> out = new ArrayList<>();
        for (String p : parts) if (p != null && !p.isBlank()) out.add(p);
        return out;
    }
}
