package com.mjos.content;

import com.mjos.calendar.CalEvent;
import com.mjos.calendar.CalendarProvider;
import com.mjos.config.MjosProperties;
import com.mjos.core.home.Area;
import com.mjos.core.home.HomeProvider;
import com.mjos.core.home.Task;
import com.mjos.core.home.Task.Action;
import com.mjos.core.home.Task.Urgency;
import org.springframework.stereotype.Component;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * 영상이 홈·캘린더에 내는 것 (docs/features/04-content.md ①).
 *  - 올릴 날 지남 빨강 / 3일 안 주황 / 오늘 촬영 보통
 *  - 이번 주 목표보다 적게 올렸고 목요일 이후면 주황 한 줄
 *  - 올린 지 7일 지났는데 성과를 안 적었으면 보통 한 줄 (30일 지나면 그만 묻는다)
 */
@Component
public class ContentHome implements HomeProvider, CalendarProvider {

    static final Map<String, String> KIND = Map.of("LONG", "긴 영상", "SHORTS", "쇼츠", "REELS", "릴스");
    static final Map<String, String> STAGE = Map.of("IDEA", "아이디어", "SHOOT", "촬영 전", "EDIT", "편집 중");

    private final VideoService videos;
    private final MjosProperties props;

    public ContentHome(VideoService videos, MjosProperties props) {
        this.videos = videos;
        this.props = props;
    }

    @Override
    public List<Task> tasks() {
        List<VideoService.Video> all = videos.videos();
        LocalDate today = LocalDate.now(props.zoneId());
        OffsetDateTime now = OffsetDateTime.now(props.zoneId());
        List<Task> out = new ArrayList<>();
        for (VideoService.Video v : all) {
            String link = "video/" + v.id();
            if (!v.stage().equals("POSTED") && v.targetDate() != null) {
                long d = ChronoUnit.DAYS.between(today, v.targetDate());
                if (d < 0)
                    out.add(new Task(Area.CONTENT, Urgency.RED, "올릴 날 지남: " + v.title(), STAGE.get(v.stage()) + " · " + (-d) + "일 지남",
                            List.of(new Action("열기", "go", link)), link));
                else if (d <= 3)
                    out.add(new Task(Area.CONTENT, d == 0 ? Urgency.RED : Urgency.ORANGE,
                            (d == 0 ? "오늘 올릴 영상: " : "올릴 영상 D-" + d + ": ") + v.title(), STAGE.get(v.stage()),
                            List.of(new Action("열기", "go", link)), link));
            }
            if (today.equals(v.shootDate()) && v.stage().equals("SHOOT"))
                out.add(new Task(Area.CONTENT, Urgency.NORMAL, "오늘 촬영: " + v.title(), "다 찍으면 [촬영 끝]", List.of(new Action("열기", "go", link)), link));
            List<String> due = v.outputs().stream()
                    .filter(o -> o.enabled() && o.statsDue(now) && o.postedAt().isAfter(now.minusDays(30)))
                    .map(o -> KIND.get(o.kind())).toList();
            if (!due.isEmpty())
                out.add(new Task(Area.CONTENT, Urgency.NORMAL, "성과 적기: " + v.title(), String.join(" · ", due) + " · 올린 지 7일",
                        List.of(new Action("적기", "go", link + "/stats")), link + "/stats"));
        }
        int goal = videos.settings().perWeek(), done = videos.weekPosted(all);
        boolean late = today.getDayOfWeek().compareTo(DayOfWeek.THURSDAY) >= 0;
        if (goal > 0 && done < goal && late) {
            long editing = all.stream().filter(v -> v.stage().equals("EDIT")).count();
            out.add(new Task(Area.CONTENT, Urgency.ORANGE, "이번 주 영상 " + done + "/" + goal,
                    editing > 0 ? "편집 중 " + editing + "개" : "편집 중인 영상이 없어요", List.of(new Action("열기", "go", "content")), "content"));
        }
        return out;
    }

    @Override
    public List<CalEvent> events(LocalDate from, LocalDate to) {
        List<CalEvent> out = new ArrayList<>();
        for (VideoService.Video v : videos.videos()) {
            String link = "video/" + v.id();
            if (in(v.shootDate(), from, to))
                out.add(CalEvent.allDay("video-" + v.id() + "-shoot", Area.CONTENT, "촬영 · " + v.title(), "", v.shootDate(), v.shootDate(), link, "content", false));
            if (!v.stage().equals("POSTED") && in(v.targetDate(), from, to))
                out.add(CalEvent.allDay("video-" + v.id() + "-target", Area.CONTENT, "올릴 날 · " + v.title(), "", v.targetDate(), v.targetDate(), link, "content", false));
            // 같은 날 올린 곳은 한 줄로: "쇼츠·릴스 올림 · 제목"
            Map<LocalDate, List<String>> byDay = new TreeMap<>();
            for (VideoService.Output o : v.outputs())
                if (o.enabled() && o.postedAt() != null) {
                    LocalDate d = o.postedAt().atZoneSameInstant(props.zoneId()).toLocalDate();
                    if (in(d, from, to)) byDay.computeIfAbsent(d, k -> new ArrayList<>()).add(KIND.get(o.kind()));
                }
            byDay.forEach((d, ks) -> out.add(CalEvent.allDay("video-" + v.id() + "-posted-" + d, Area.CONTENT,
                    String.join("·", ks) + " 올림 · " + v.title(), "", d, d, link, "content", false)));
        }
        return out;
    }

    private static boolean in(LocalDate d, LocalDate from, LocalDate to) {
        return d != null && !d.isBefore(from) && d.isBefore(to);
    }
}
