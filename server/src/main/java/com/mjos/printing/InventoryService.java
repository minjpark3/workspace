package com.mjos.printing;

import com.mjos.core.BusinessException;
import com.mjos.core.Fmt;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/**
 * 필라멘트·부자재 재고. 숫자 컬럼을 직접 고치지 않고 stock_movements 원장에 기록만 쌓는다.
 *   RECEIVE  입고          on_hand +q
 *   RESERVE  주문 접수 예약  reserved +q
 *   RELEASE  예약 해제      reserved -q
 *   CONSUME  출력 완료 차감  on_hand -q, reserved -q
 *   ADJUST   수동 보정      on_hand ±q
 */
@Service
public class InventoryService {

    public record Stock(long id, String code, String kind, String name, String unit, BigDecimal unitCost,
                        BigDecimal onHand, BigDecimal reserved, BigDecimal safetyStock) {
        public BigDecimal available() {
            return onHand.subtract(reserved);
        }

        public boolean belowSafety() {
            return available().compareTo(safetyStock) < 0;
        }
    }

    private static final String STOCK_SQL = """
            select m.id, m.code, m.kind, m.name, m.unit, m.unit_cost,
                   coalesce(sum(s.delta_on_hand), 0)  as on_hand,
                   coalesce(sum(s.delta_reserved), 0) as reserved,
                   m.safety_stock
            from materials m left join stock_movements s on s.material_id = m.id
            where m.active %s
            group by m.id order by m.kind, m.code""";

    private final JdbcClient jdbc;

    public InventoryService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<Stock> all() {
        return jdbc.sql(STOCK_SQL.formatted("")).query(Stock.class).list();
    }

    public Stock byCode(String code) {
        return jdbc.sql(STOCK_SQL.formatted("and m.code = ?")).param(code.toUpperCase()).query(Stock.class).optional()
                .orElseThrow(() -> new BusinessException("재고 코드 없음: " + code));
    }

    public List<Stock> shortages() {
        return all().stream().filter(Stock::belowSafety).toList();
    }

    @Transactional
    public String receive(String code, BigDecimal qty, BigDecimal unitCost) {
        if (qty.signum() <= 0) throw new BusinessException("입고 수량은 0보다 커야 합니다");
        Stock s = byCode(code);
        if (unitCost != null) {
            // 이동평균 단가
            BigDecimal onHand = s.onHand().max(BigDecimal.ZERO);
            BigDecimal total = onHand.multiply(s.unitCost()).add(qty.multiply(unitCost));
            BigDecimal avg = total.divide(onHand.add(qty), 4, RoundingMode.HALF_UP);
            jdbc.sql("update materials set unit_cost = ? where id = ?").params(avg, s.id()).update();
        }
        move(s.id(), null, "RECEIVE", qty, BigDecimal.ZERO, "입고");
        Stock after = byCode(code);
        return "📥 " + after.name() + " 입고 " + Fmt.qty(qty) + after.unit() + " → 가용 " + Fmt.qty(after.available()) + after.unit();
    }

    /** 승인 후 실행되는 수동 보정 (StockAdjustHandler) */
    @Transactional
    public String adjust(String code, BigDecimal delta, String reason) {
        Stock s = byCode(code);
        move(s.id(), null, "ADJUST", delta, BigDecimal.ZERO, reason);
        Stock after = byCode(code);
        return "📦 " + after.name() + " " + (delta.signum() > 0 ? "+" : "") + Fmt.qty(delta) + after.unit()
                + " (" + reason + ") → 현재고 " + Fmt.qty(after.onHand()) + after.unit();
    }

    public void reserve(long materialId, long orderId, BigDecimal qty, String note) {
        move(materialId, orderId, "RESERVE", BigDecimal.ZERO, qty, note);
    }

    /** 주문에 남아있는 예약을 실제 차감으로 전환 */
    public void consumeOrder(long orderId) {
        for (Reserved r : reservedFor(orderId)) {
            move(r.materialId(), orderId, "CONSUME", r.qty().negate(), r.qty().negate(), "출력 완료 차감");
        }
    }

    /** 주문 취소 시 예약 해제 */
    public void releaseOrder(long orderId) {
        for (Reserved r : reservedFor(orderId)) {
            move(r.materialId(), orderId, "RELEASE", BigDecimal.ZERO, r.qty().negate(), "주문 취소 예약 해제");
        }
    }

    private record Reserved(long materialId, BigDecimal qty) {}

    private List<Reserved> reservedFor(long orderId) {
        return jdbc.sql("""
                select material_id, sum(delta_reserved) as qty from stock_movements
                where order_id = ? group by material_id having sum(delta_reserved) > 0""")
                .param(orderId).query(Reserved.class).list();
    }

    private void move(long materialId, Long orderId, String type, BigDecimal dOnHand, BigDecimal dReserved, String note) {
        jdbc.sql("""
                insert into stock_movements(material_id, order_id, movement_type, delta_on_hand, delta_reserved, note)
                values (?,?,?,?,?,?)""")
                .params(materialId, orderId, type, dOnHand, dReserved, note).update();
    }

    public String text() {
        StringBuilder sb = new StringBuilder("📦 재고 (가용 / 현재고)\n");
        String kind = "";
        for (Stock s : all()) {
            if (!s.kind().equals(kind)) {
                kind = s.kind();
                sb.append("\n[").append(kindLabel(kind)).append("]\n");
            }
            sb.append(s.belowSafety() ? "⚠️ " : "- ").append(s.code()).append(" ").append(s.name()).append(": ")
                    .append(Fmt.qty(s.available())).append(" / ").append(Fmt.qty(s.onHand())).append(s.unit());
            if (s.belowSafety()) sb.append(" (안전재고 ").append(Fmt.qty(s.safetyStock())).append(")");
            sb.append('\n');
        }
        if (sb.indexOf("[") < 0) sb.append("\n등록된 자재가 없습니다. README의 '상품·자재 등록'을 참고하세요.");
        return sb.toString().trim();
    }

    public String shortageLine() {
        List<Stock> s = shortages();
        if (s.isEmpty()) return "없음";
        return String.join(", ", s.stream().map(x -> x.name() + "(" + Fmt.qty(x.available()) + x.unit() + ")").toList());
    }

    private static String kindLabel(String kind) {
        return switch (kind) {
            case "FILAMENT" -> "필라멘트";
            case "PART" -> "부자재";
            case "PACKAGING" -> "포장재";
            default -> kind;
        };
    }
}
