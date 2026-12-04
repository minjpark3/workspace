package com.mjos.printing;

import com.mjos.calendar.CalEvent;
import com.mjos.calendar.CalendarProvider;
import com.mjos.config.MjosProperties;
import com.mjos.core.home.*;
import com.mjos.core.home.Task.Action;
import com.mjos.core.home.Task.Urgency;
import org.springframework.stereotype.Component;

import java.text.NumberFormat;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 3D 영역이 홈에 내는 할 일·일정 (docs/features/00-app-frame.md 의 공통 규칙).
 *  빨강: 납기 오늘·지남, 재고 부족 / 주황: 납기 내일, 입금 3일 넘게 대기 / 보통: 나머지
 */
@Component
public class PrintingHome implements HomeProvider, CalendarProvider {

    private final OrderService orders;
    private final PrintService print;
    private final StockService stock;
    private final MjosProperties props;

    public PrintingHome(OrderService orders, PrintService print, StockService stock, MjosProperties props) {
        this.orders = orders;
        this.print = print;
        this.stock = stock;
        this.props = props;
    }

    private LocalDate today() {
        return LocalDate.now(props.zoneId());
    }

    Urgency urgency(OrderService.Order o) {
        LocalDate t = today();
        if (o.dueDate() != null && !o.dueDate().isAfter(t)) return Urgency.RED;
        if (o.dueDate() != null && o.dueDate().equals(t.plusDays(1))) return Urgency.ORANGE;
        if (o.stage() == OrderService.Stage.AWAITING_PAYMENT
                && ChronoUnit.DAYS.between(o.createdAt().atZoneSameInstant(props.zoneId()).toLocalDate(), t) >= 3) return Urgency.ORANGE;
        return Urgency.NORMAL;
    }

    String dday(LocalDate d) {
        long n = ChronoUnit.DAYS.between(today(), d);
        return n < 0 ? (-n) + "일 지남" : n == 0 ? "오늘" : "D-" + n;
    }

    @Override
    public List<Task> tasks() {
        List<Task> out = new ArrayList<>();
        for (OrderService.Order o : orders.list("open", null)) {
            String who = "#" + o.id() + " " + o.customer();
            String due = o.dueDate() == null ? "" : " · 납기 " + dday(o.dueDate());
            String link = "orders/" + o.id();
            Urgency u = urgency(o);
            switch (o.stage()) {
                case AWAITING_PAYMENT -> {
                    long waited = ChronoUnit.DAYS.between(o.createdAt().atZoneSameInstant(props.zoneId()).toLocalDate(), today());
                    out.add(new Task(Area.THREE_D, u, who + " 입금 확인", won(o.total()) + " · " + (waited == 0 ? "오늘 들어옴" : waited + "일째 대기") + due,
                            List.of(new Action("입금 확인", "order.pay", String.valueOf(o.id()))), link));
                }
                case MADE -> out.add(new Task(Area.THREE_D, u, who + " 발송", items(o) + due,
                        List.of(new Action("송장 입력", "order.ship", String.valueOf(o.id()))), link));
                case RECEIVED, MAKING -> {
                    if (u != Urgency.NORMAL) out.add(new Task(Area.THREE_D, u, who + " 제작", items(o) + due,
                            o.items().stream().anyMatch(i -> i.status().equals("WAIT")) ? List.of(new Action("출력하기", "go", "print")) : List.of(), link));
                }
                default -> { }
            }
        }
        for (PrintService.Job j : print.running()) {
            out.add(new Task(Area.THREE_D, Urgency.NORMAL, j.printer() + " 출력 중",
                    String.join(", ", j.items().stream().map(i -> "#" + i.orderId() + " " + i.productName()).toList()),
                    List.of(new Action("완료", "job.done", String.valueOf(j.id())), new Action("실패", "job.fail", String.valueOf(j.id()))), "print"));
        }
        int waiting = print.waiting().stream().mapToInt(PrintService.WaitingItem::qty).sum();
        if (waiting > 0) out.add(new Task(Area.THREE_D, Urgency.NORMAL, "출력 대기 " + waiting + "개", "같은 색끼리 묶어서 한 판에",
                List.of(new Action("출력하기", "go", "print")), "print"));
        for (var f : stock.filaments()) {
            if (f.low()) out.add(new Task(Area.THREE_D, Urgency.RED, f.name() + " 부족", f.spools() + "스풀 남음 · 기준 " + f.minSpools(),
                    List.of(new Action("입고", "stock.in", "FILAMENT:" + f.id())), "stock/FILAMENT/" + f.id()));
        }
        for (var p : stock.parts()) {
            if (p.low()) out.add(new Task(Area.THREE_D, Urgency.RED, p.name() + " 부족", p.qty() + "개 남음 · 기준 " + p.minQty(),
                    List.of(new Action("입고", "stock.in", "PART:" + p.id())), "stock/PART/" + p.id()));
        }
        return out;
    }

    @Override
    public List<CalEvent> events(LocalDate from, LocalDate to) {
        return orders.list("open", null).stream()
                .filter(o -> o.dueDate() != null && !o.dueDate().isBefore(from) && o.dueDate().isBefore(to))
                .map(o -> CalEvent.allDay("3d-due-" + o.id(), Area.THREE_D, "#" + o.id() + " " + o.customer() + " 출고 마감", items(o),
                        o.dueDate(), o.dueDate(), "orders/" + o.id(), "3d", false))
                .toList();
    }

    private static String items(OrderService.Order o) {
        return String.join(", ", o.items().stream().map(i -> i.productName() + " ×" + i.qty()).toList());
    }

    private static String won(long n) {
        return NumberFormat.getNumberInstance(Locale.KOREA).format(n) + "원";
    }
}
