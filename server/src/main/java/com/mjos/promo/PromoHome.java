package com.mjos.promo;

import com.mjos.calendar.CalEvent;
import com.mjos.calendar.CalendarProvider;
import com.mjos.config.MjosProperties;
import com.mjos.core.home.*;
import com.mjos.core.home.Task.Action;
import com.mjos.core.home.Task.Urgency;
import org.springframework.stereotype.Component;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * 홍보물이 홈에 내는 할 일 (주 1회 목표).
 *  - 이번 주에 올린 게 없으면: 월~수 보통, 목요일부터 주황
 *  - 사실 확인 대기 / 만들다 만 홍보물은 한 줄씩
 */
@Component
public class PromoHome implements HomeProvider, CalendarProvider {

    private static final java.util.Map<String, String> LABEL = java.util.Map.of("card", "카드뉴스", "reel", "릴스", "blog", "블로그", "column", "칼럼");

    private final PromoService promo;
    private final MjosProperties props;

    public PromoHome(PromoService promo, MjosProperties props) {
        this.promo = promo;
        this.props = props;
    }

    @Override
    public List<Task> tasks() {
        List<PromoService.Post> posts = promo.posts();
        List<Task> out = new ArrayList<>();
        for (PromoService.Post p : posts) {
            switch (p.stage()) {
                case "TOPIC" -> out.add(task(Urgency.NORMAL, "홍보물 내용 정리: " + p.title(), "AI에게 핵심 내용 받기", p));
                case "CHECK" -> out.add(task(Urgency.NORMAL, "홍보물 사실 확인: " + p.title(), "확인하고 승인하면 카드뉴스·릴스를 만들 수 있어요", p));
                case "MAKING" -> out.add(task(Urgency.NORMAL, "홍보물 마무리: " + p.title(),
                        p.outputs().isEmpty() ? "카드뉴스·릴스·블로그·칼럼 만들기" : "만든 것 " + p.outputs().size() + "개 · 아직 올리지 않음", p));
                default -> {   // 올린 게 있어도, 만들어 두고 안 올린 형태가 있으면 (일주일 동안만) 알려준다
                    List<String> left = p.outputs().entrySet().stream().filter(e -> e.getValue().postedAt() == null)
                            .map(e -> LABEL.get(e.getKey())).toList();
                    boolean recent = p.createdAt().isAfter(java.time.OffsetDateTime.now().minusDays(7));
                    if (!left.isEmpty() && recent)
                        out.add(task(Urgency.NORMAL, "안 올린 홍보물: " + p.title(), String.join(" · ", left) + " 만들어 둠", p));
                }
            }
        }
        if (!promo.weekDone(posts) && out.isEmpty()) {
            boolean late = LocalDate.now(props.zoneId()).getDayOfWeek().compareTo(DayOfWeek.THURSDAY) >= 0;
            out.add(new Task(Area.INTERIOR, late ? Urgency.ORANGE : Urgency.NORMAL, "이번 주 인테리어 팁 아직 없음",
                    "주 1회 · 팁 하나로 카드뉴스·릴스·블로그·칼럼", List.of(new Action("만들기", "go", "promo")), "promo"));
        }
        return out;
    }

    private static Task task(Urgency u, String title, String detail, PromoService.Post p) {
        return new Task(Area.INTERIOR, u, title, detail, List.of(new Action("열기", "go", "post/" + p.id())), "post/" + p.id());
    }

    @Override
    public List<CalEvent> events(LocalDate from, LocalDate to) {
        List<CalEvent> out = new ArrayList<>();
        for (PromoService.Post p : promo.posts())
            p.outputs().forEach((f, o) -> {
                if (o.postedAt() == null) return;
                LocalDate d = o.postedAt().atZoneSameInstant(props.zoneId()).toLocalDate();
                if (d.isBefore(from) || !d.isBefore(to)) return;
                out.add(CalEvent.allDay("promo-" + p.id() + "-" + f, Area.INTERIOR, LABEL.getOrDefault(f, f) + " 올림 · " + p.title(),
                        o.url() == null ? "" : o.url(), d, d, "post/" + p.id(), "promo", false));
            });
        return out;
    }
}
