package com.mjos.printing;

import com.mjos.core.AuditLog;
import com.mjos.core.Fmt;
import com.mjos.core.Notifier;
import com.mjos.printing.PrinterGateway.Snapshot;
import com.mjos.printing.PrinterGateway.State;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/** 주기적으로 프린터 상태를 읽어 DB에 반영하고, 출력 시작/완료/실패 전이를 감지해 알린다. */
@Component
public class PrinterMonitor {

    private final PrinterGateway gateway;
    private final PrinterService printers;
    private final MaintenanceService maintenance;
    private final OrderService orders;
    private final JdbcClient jdbc;
    private final Notifier notifier;
    private final AuditLog audit;

    public PrinterMonitor(PrinterGateway gateway, PrinterService printers, MaintenanceService maintenance,
                          OrderService orders, JdbcClient jdbc, Notifier notifier, AuditLog audit) {
        this.gateway = gateway;
        this.printers = printers;
        this.maintenance = maintenance;
        this.orders = orders;
        this.jdbc = jdbc;
        this.notifier = notifier;
        this.audit = audit;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void init() {
        printers.syncFromConfig();
    }

    @Scheduled(fixedDelayString = "#{${mjos.printers.poll-seconds:30} * 1000}", initialDelay = 10_000)
    public void poll() {
        List<Snapshot> snaps;
        try {
            snaps = gateway.fetch();
        } catch (Exception e) {
            audit.error("printer", "프린터 상태 수집 실패", e);
            return;
        }
        for (Snapshot s : snaps) {
            try {
                apply(s);
            } catch (Exception e) {
                audit.error("printer", "프린터 상태 반영 실패: " + s.code(), e);
            }
        }
    }

    void apply(Snapshot s) {
        String prev = jdbc.sql("select status from printers where code = ?").param(s.code()).query(String.class).optional().orElse("UNKNOWN");
        State now = s.state();
        jdbc.sql("""
                update printers set status=?, progress=?, remaining_min=?, current_job=?, last_seen_at=now(), updated_at=now()
                where code=?""")
                .params(now.name(), s.progress(), s.remainingMin(), s.jobName(), s.code()).update();

        boolean wasPrinting = prev.equals("PRINTING") || prev.equals("PAUSED");
        if (now == State.PRINTING && !wasPrinting) onStart(s);
        if (wasPrinting && (now == State.FINISHED || now == State.IDLE)) onEnd(s, true);
        if (wasPrinting && now == State.FAILED) onEnd(s, false);
    }

    private void onStart(Snapshot s) {
        jdbc.sql("insert into print_jobs(printer_code, job_name, started_at) values (?,?,now())")
                .params(s.code(), s.jobName()).update();
    }

    private void onEnd(Snapshot s, boolean success) {
        Integer minutes = jdbc.sql("""
                update print_jobs set ended_at=now(), result=?,
                  duration_min = greatest(0, extract(epoch from (now() - started_at))::int / 60)
                where id = (select id from print_jobs where printer_code=? and result='RUNNING' order by started_at desc limit 1)
                returning duration_min""")
                .params(success ? "FINISHED" : "FAILED", s.code())
                .query(Integer.class).optional().orElse(0);
        jdbc.sql("update printers set total_print_minutes = total_print_minutes + ? where code = ?")
                .params(minutes, s.code()).update();

        if (success) {
            List<List<Notifier.Button>> rows = new ArrayList<>();
            for (var o : orders.activeOrders().stream().limit(5).toList()) {
                rows.add(List.of(new Notifier.Button("주문#" + o.id() + " 출력 완료 처리", "op:" + o.id())));
            }
            notifier.send("✅ " + s.code() + " 출력 완료" + (s.jobName() == null ? "" : " — " + s.jobName())
                    + " (" + Fmt.minutes(minutes) + ")"
                    + (rows.isEmpty() ? "" : "\n어느 주문 건이면 눌러주세요 (재고가 실제 차감됩니다)."), rows);
        } else {
            notifier.send("❌ " + s.code() + " 출력 실패/오류" + (s.jobName() == null ? "" : " — " + s.jobName())
                    + "\n손실된 필라멘트는 /stock adjust 코드 -수량 사유 로 기록하세요.");
        }
        maintenance.checkDue(s.code()).ifPresent(notifier::send);
    }
}
