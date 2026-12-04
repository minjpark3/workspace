package com.mjos.printing;

import com.mjos.core.BusinessException;
import com.mjos.core.Notifier;
import com.mjos.core.Reasons;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * 재고 = 변동 기록의 합계. 숫자를 직접 고치지 않는다.
 *  - 직접 입고·빼기는 기록으로 남고, 사유를 골라 되돌릴 수 있다 (되돌려도 기록은 남음).
 *  - 출력·주문 취소로 생긴 기록은 auto=true 이고 되돌릴 수 없다 (쓴 필라멘트는 돌아오지 않으니까).
 */
@Service
public class StockService {

    public enum ItemType { FILAMENT, PART }

    /** 필라멘트 재고: 총량(g)을 스풀 단위로 나눠 보여준다. "새 스풀 N개 + 쓰는 중 약 Xg" */
    public record FilamentStock(long id, String material, String colorName, String hex, int spoolG, int minSpools,
                                long totalG) {
        @JsonProperty public long spools() { return Math.max(0, totalG) / spoolG; }
        @JsonProperty public long openG() { return Math.max(0, totalG) % spoolG; }
        @JsonProperty public boolean low() { return spools() < minSpools; }
        @JsonProperty public String name() { return material + " " + colorName; }
    }

    public record PartStock(long id, String name, int minQty, long qty) {
        @JsonProperty public boolean low() { return qty < minQty; }
    }

    public record Move(long id, String itemType, long itemId, String itemName, String unit, int delta, String reason,
                       boolean auto, OffsetDateTime createdAt, OffsetDateTime undoneAt, String undoReason) {}

    private static final String FILAMENT_SQL = """
            select f.id, f.material, f.color_name, f.hex, f.spool_g, f.min_spools,
                   coalesce(sum(case when m.unit = 'spool' then m.delta * f.spool_g else m.delta end), 0) as total_g
            from filaments f
            left join stock_moves m on m.item_type = 'FILAMENT' and m.item_id = f.id and m.undone_at is null
            where %s group by f.id order by f.id""";

    private static final String PART_SQL = """
            select p.id, p.name, p.min_qty, coalesce(sum(m.delta), 0) as qty
            from parts p
            left join stock_moves m on m.item_type = 'PART' and m.item_id = p.id and m.undone_at is null
            where %s group by p.id order by p.id""";

    private final JdbcClient jdbc;
    private final Notifier notifier;

    public StockService(JdbcClient jdbc, Notifier notifier) {
        this.jdbc = jdbc;
        this.notifier = notifier;
    }

    // ------------------------------------------------------------ 조회
    public List<FilamentStock> filaments() {
        return jdbc.sql(FILAMENT_SQL.formatted("not f.hidden")).query(FilamentStock.class).list();
    }

    public FilamentStock filament(long id) {
        return jdbc.sql(FILAMENT_SQL.formatted("f.id = ?")).param(id).query(FilamentStock.class).optional()
                .orElseThrow(() -> new BusinessException("필라멘트가 없어요"));
    }

    public List<PartStock> parts() {
        return jdbc.sql(PART_SQL.formatted("not p.hidden")).query(PartStock.class).list();
    }

    public PartStock part(long id) {
        return jdbc.sql(PART_SQL.formatted("p.id = ?")).param(id).query(PartStock.class).optional()
                .orElseThrow(() -> new BusinessException("부자재가 없어요"));
    }

    public List<Move> history(ItemType type, long itemId) {
        return jdbc.sql(MOVE_SQL + " where m.item_type = ? and m.item_id = ? order by m.id desc")
                .params(type.name(), itemId).query(Move.class).list();
    }

    private static final String MOVE_SQL = """
            select m.id, m.item_type, m.item_id,
                   case when m.item_type = 'FILAMENT' then f.material || ' ' || f.color_name else p.name end as item_name,
                   m.unit, m.delta, m.reason, m.auto, m.created_at, m.undone_at, m.undo_reason
            from stock_moves m
            left join filaments f on m.item_type = 'FILAMENT' and f.id = m.item_id
            left join parts p on m.item_type = 'PART' and p.id = m.item_id""";

    // ------------------------------------------------------------ 직접 입고·빼기
    /** @param unit 필라멘트: spool 또는 g, 부자재: ea */
    @Transactional
    public Move stockIn(ItemType type, long itemId, String unit, int qty) {
        checkUnit(type, unit);
        if (qty <= 0) throw new BusinessException("수량은 1 이상이어야 해요");
        exists(type, itemId);
        Move m = get(record(type, itemId, unit, qty, "입고", false, null, null));
        if (!isLow(type, itemId)) resetLowAlert(type, itemId);
        return m;
    }

    @Transactional
    public Move stockOut(ItemType type, long itemId, String unit, int qty, String reason) {
        checkUnit(type, unit);
        Reasons.require(Reasons.Kind.STOCK_OUT, reason);
        if (qty <= 0) throw new BusinessException("수량은 1 이상이어야 해요");
        long have = available(type, itemId, unit);
        if (qty > have) throw new BusinessException("지금 " + have + unitLabel(type, unit) + "뿐이라 그보다 많이 뺄 수 없어요");
        Move m = get(record(type, itemId, unit, -qty, reason, false, null, null));
        checkLow(type, itemId);
        return m;
    }

    /** 직접 입력한 기록만 되돌릴 수 있다. 되돌린 결과 재고가 음수가 되면 거부. */
    @Transactional
    public Move undo(long moveId, String reason) {
        Reasons.require(Reasons.Kind.UNDO, reason);
        Move m = get(moveId);
        if (m.auto()) throw new BusinessException("출력·취소로 자동 생긴 기록은 되돌릴 수 없어요. 실제와 다르면 '빼기 → 실사 보정'을 써주세요");
        if (m.undoneAt() != null) throw new BusinessException("이미 되돌린 기록이에요");
        ItemType type = ItemType.valueOf(m.itemType());
        if (m.delta() > 0) {
            long have = available(type, m.itemId(), m.unit());
            if (m.delta() > have) throw new BusinessException("이미 사용해서 되돌릴 수 없어요. '빼기 → 실사 보정'으로 맞춰주세요");
        }
        int n = jdbc.sql("update stock_moves set undone_at = now(), undo_reason = ? where id = ? and undone_at is null")
                .params(reason, moveId).update();
        if (n == 0) throw new BusinessException("이미 되돌린 기록이에요");
        return get(moveId);
    }

    // ------------------------------------------------------------ 다른 기능이 부르는 자동 기록
    long autoMove(ItemType type, long itemId, String unit, int delta, String reason, String refType, long refId) {
        if (delta == 0) return 0;
        long id = record(type, itemId, unit, delta, reason, true, refType, refId);
        if (delta < 0) checkLow(type, itemId);
        return id;
    }

    /** 처음 등록할 때의 수량 (직접 입력 기록이라 되돌릴 수 있다) */
    void initial(ItemType type, long itemId, String unit, int qty) {
        if (qty > 0) record(type, itemId, unit, qty, "처음 등록", false, null, null);
    }

    // ------------------------------------------------------------ 내부
    private long record(ItemType type, long itemId, String unit, int delta, String reason, boolean auto, String refType, Long refId) {
        return jdbc.sql("""
                insert into stock_moves(item_type, item_id, unit, delta, reason, auto, ref_type, ref_id)
                values (?,?,?,?,?,?,?,?) returning id""")
                .params(type.name(), itemId, unit, delta, reason, auto, refType, refId).query(Long.class).single();
    }

    private Move get(long id) {
        return jdbc.sql(MOVE_SQL + " where m.id = ?").param(id).query(Move.class).optional()
                .orElseThrow(() -> new BusinessException("기록이 없어요"));
    }

    private long available(ItemType type, long itemId, String unit) {
        if (type == ItemType.PART) return part(itemId).qty();
        FilamentStock f = filament(itemId);
        return unit.equals("spool") ? f.spools() : Math.max(0, f.totalG());
    }

    private void exists(ItemType type, long itemId) {
        if (type == ItemType.PART) part(itemId);
        else filament(itemId);
    }

    private boolean isLow(ItemType type, long itemId) {
        return type == ItemType.PART ? part(itemId).low() : filament(itemId).low();
    }

    private static void checkUnit(ItemType type, String unit) {
        boolean ok = type == ItemType.PART ? "ea".equals(unit) : "spool".equals(unit) || "g".equals(unit);
        if (!ok) throw new BusinessException("단위가 올바르지 않아요");
    }

    private static String unitLabel(ItemType type, String unit) {
        return type == ItemType.PART ? "개" : unit.equals("spool") ? "스풀" : "g";
    }

    /** 기준보다 적어지는 순간 텔레그램 알림 (이미 부족했던 상태에서 또 빠지면 다시 보내지 않음) */
    private void checkLow(ItemType type, long itemId) {
        if (type == ItemType.FILAMENT) {
            FilamentStock f = filament(itemId);
            if (f.low() && lastAlerted("F" + itemId, f.spools())) notifier.send("📦 재고 부족: " + f.name() + " 새 스풀 " + f.spools() + "개 (기준 " + f.minSpools() + ")");
        } else {
            PartStock p = part(itemId);
            if (p.low() && lastAlerted("P" + itemId, p.qty())) notifier.send("📦 재고 부족: " + p.name() + " " + p.qty() + "개 (기준 " + p.minQty() + ")");
        }
    }

    /** 같은 항목은 "부족해진 순간" 한 번만 알린다. 다시 기준 이상으로 채워지면 초기화. */
    private boolean lastAlerted(String key, long now) {
        String k = "low-alert:" + key;
        boolean already = jdbc.sql("select count(*) from kv_store where key = ?").param(k).query(Long.class).single() > 0;
        if (already) return false;
        jdbc.sql("insert into kv_store(key, value) values (?, ?)").params(k, String.valueOf(now)).update();
        return true;
    }

    /** 입고로 기준 이상이 되면 다음 부족 때 다시 알리도록 */
    void resetLowAlert(ItemType type, long itemId) {
        jdbc.sql("delete from kv_store where key = ?").param("low-alert:" + (type == ItemType.FILAMENT ? "F" : "P") + itemId).update();
    }
}
