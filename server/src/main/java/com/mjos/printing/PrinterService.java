package com.mjos.printing;

import com.mjos.config.MjosProperties;
import com.mjos.core.Fmt;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;
import java.util.List;

@Service
public class PrinterService {

    public record Printer(String code, String name, int powerWatts, String status, int progress, int remainingMin,
                          String currentJob, long totalPrintMinutes, OffsetDateTime lastSeenAt) {}

    private final JdbcClient jdbc;
    private final MjosProperties props;

    public PrinterService(JdbcClient jdbc, MjosProperties props) {
        this.jdbc = jdbc;
        this.props = props;
    }

    /** 설정의 프린터 목록을 DB에 등록하고 기본 점검 항목을 만든다. */
    public void syncFromConfig() {
        for (var p : props.printers().list()) {
            jdbc.sql("""
                    insert into printers(code, name, power_watts) values (?,?,?)
                    on conflict (code) do update set name = excluded.name, power_watts = excluded.power_watts""")
                    .params(p.code(), p.name(), p.powerWatts()).update();
            for (var m : DEFAULT_MAINTENANCE) {
                jdbc.sql("insert into maintenance_items(printer_code, item, interval_hours) values (?,?,?) on conflict do nothing")
                        .params(p.code(), m.item, m.hours).update();
            }
        }
    }

    private record Default(String item, int hours) {}

    // 일반적인 권장 주기(대략치). /maintenance 또는 DB에서 자유롭게 수정.
    private static final List<Default> DEFAULT_MAINTENANCE = List.of(
            new Default("노즐 점검", 200),
            new Default("레일·리드스크류 윤활", 300),
            new Default("벨트 장력 점검", 500),
            new Default("카본 필터 교체", 720));

    public List<Printer> all() {
        return jdbc.sql("select code, name, power_watts, status, progress, remaining_min, current_job, total_print_minutes, last_seen_at from printers order by code")
                .query(Printer.class).list();
    }

    public double avgPowerWatts() {
        return all().stream().mapToInt(Printer::powerWatts).average().orElse(150);
    }

    public String statusText() {
        StringBuilder sb = new StringBuilder("🖨 프린터 현황\n");
        for (Printer p : all()) {
            sb.append("- ").append(p.code()).append(": ").append(label(p.status()));
            if ("PRINTING".equals(p.status()) || "PAUSED".equals(p.status())) {
                sb.append(" ").append(p.progress()).append("% · 남은 ").append(Fmt.minutes(p.remainingMin()));
                if (p.currentJob() != null) sb.append("\n   ").append(p.currentJob());
            }
            sb.append('\n');
        }
        return sb.toString().trim();
    }

    public String shortLine() {
        StringBuilder sb = new StringBuilder();
        for (Printer p : all()) {
            if (!sb.isEmpty()) sb.append(" / ");
            sb.append(p.code()).append(' ').append(label(p.status()));
            if ("PRINTING".equals(p.status())) sb.append("(").append(p.progress()).append("%)");
        }
        return sb.toString();
    }

    public static String label(String status) {
        return switch (status) {
            case "PRINTING" -> "출력 중";
            case "PAUSED" -> "일시정지";
            case "FINISHED" -> "완료(회수 대기)";
            case "FAILED" -> "오류";
            case "IDLE" -> "대기";
            case "OFFLINE" -> "오프라인";
            default -> "알 수 없음";
        };
    }
}
