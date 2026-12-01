package com.mjos.printing;

import com.mjos.core.BusinessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;

@Service
public class MaintenanceService {

    public record Item(long id, String printerCode, String item, int intervalHours, long lastDoneMinutes, long totalPrintMinutes) {
        public long usedMinutes() {
            return totalPrintMinutes - lastDoneMinutes;
        }

        public boolean due() {
            return usedMinutes() >= intervalHours * 60L;
        }
    }

    private final JdbcClient jdbc;

    public MaintenanceService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<Item> all() {
        return jdbc.sql("""
                select m.id, m.printer_code, m.item, m.interval_hours, m.last_done_minutes, p.total_print_minutes
                from maintenance_items m join printers p on p.code = m.printer_code
                order by m.printer_code, m.item""").query(Item.class).list();
    }

    public Optional<String> checkDue(String printerCode) {
        List<Item> due = all().stream().filter(i -> i.printerCode().equals(printerCode) && i.due()).toList();
        if (due.isEmpty()) return Optional.empty();
        StringBuilder sb = new StringBuilder("🔧 " + printerCode + " 점검 시기 도래\n");
        due.forEach(i -> sb.append("- ").append(i.item()).append(" (").append(i.usedMinutes() / 60).append("h / 주기 ").append(i.intervalHours()).append("h)\n"));
        sb.append("점검 후 /maintenance done ").append(printerCode).append(" 항목명");
        return Optional.of(sb.toString());
    }

    public String text() {
        StringBuilder sb = new StringBuilder("🔧 유지보수 현황\n");
        String last = "";
        for (Item i : all()) {
            if (!i.printerCode().equals(last)) {
                sb.append("\n[").append(i.printerCode()).append("] 누적 ").append(i.totalPrintMinutes() / 60).append("h\n");
                last = i.printerCode();
            }
            sb.append(i.due() ? "  ⚠️ " : "  - ").append(i.item()).append(": ")
                    .append(i.usedMinutes() / 60).append("/").append(i.intervalHours()).append("h\n");
        }
        return sb.toString().trim();
    }

    public String markDoneById(long id) {
        int n = jdbc.sql("""
                update maintenance_items m set last_done_minutes = p.total_print_minutes, last_done_at = now()
                from printers p where p.code = m.printer_code and m.id = ?""").param(id).update();
        if (n == 0) throw new BusinessException("점검 항목 없음");
        return "🔧 점검 완료로 기록했어요";
    }

    public String markDone(String printerCode, String itemKeyword) {
        int n = jdbc.sql("""
                update maintenance_items m set last_done_minutes = p.total_print_minutes, last_done_at = now()
                from printers p where p.code = m.printer_code and m.printer_code = ? and m.item like ?""")
                .params(printerCode.toUpperCase(), "%" + itemKeyword + "%").update();
        if (n == 0) throw new BusinessException("해당 점검 항목이 없습니다: " + printerCode + " " + itemKeyword);
        return "🔧 " + printerCode.toUpperCase() + " '" + itemKeyword + "' 점검 완료 기록 (" + n + "건)";
    }
}
