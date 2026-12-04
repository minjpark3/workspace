package com.mjos.printing;

import com.mjos.config.MjosProperties;
import com.mjos.core.BusinessException;
import com.mjos.core.Reasons;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.*;

/**
 * 주문: 입력 → (입금 대기) → 접수 → 제작 중 → 제작 완료 → 발송 완료, 어느 단계에서든 취소.
 * 단계는 저장하지 않고 입금·품목 상태·발송·취소에서 계산한다.
 */
@Service
public class OrderService {

    public static final Map<String, String> CHANNELS = new LinkedHashMap<>();
    static {
        CHANNELS.put("dm", "인스타 DM");
        CHANNELS.put("friend", "지인");
        CHANNELS.put("smartstore", "스마트스토어");
        CHANNELS.put("idus", "아이디어스");
    }
    /** 결제가 끝난 채 들어오는 채널 → 바로 접수 */
    private static final Set<String> PREPAID = Set.of("smartstore", "idus");
    public static final int MAX_COLORS = 16;

    public enum Stage {
        CANCELLED("취소"), AWAITING_PAYMENT("입금 대기"), RECEIVED("접수"), MAKING("제작 중"), MADE("제작 완료"), SHIPPED("발송 완료");
        public final String label;
        Stage(String l) { this.label = l; }
    }

    public record NewItem(long productId, int qty, List<Long> colors, String engraving) {}

    public record NewOrder(String channel, String customer, LocalDate dueDate, List<NewItem> items) {}

    public record Item(long id, long productId, String productName, int qty, int unitPrice, String engraving, String status,
                       List<Long> colors) {}

    public record Order(long id, String channel, String customer, LocalDate dueDate, OffsetDateTime createdAt,
                        OffsetDateTime paidAt, String shipCarrier, String shipNo, OffsetDateTime shippedAt,
                        OffsetDateTime cancelledAt, String cancelReason, List<Item> items) {
        @JsonProperty public int total() { return items.stream().mapToInt(i -> i.unitPrice() * i.qty()).sum(); }

        @JsonProperty public Stage stage() {
            if (cancelledAt != null) return Stage.CANCELLED;
            if (paidAt == null) return Stage.AWAITING_PAYMENT;
            if (shippedAt != null) return Stage.SHIPPED;
            if (items.stream().allMatch(i -> i.status().equals("DONE"))) return Stage.MADE;
            if (items.stream().anyMatch(i -> !i.status().equals("WAIT"))) return Stage.MAKING;
            return Stage.RECEIVED;
        }
    }

    public record Customer(String customer, String channel) {}

    public record MonthSales(int orders, long sales) {}

    private record Head(long id, String channel, String customer, LocalDate dueDate, OffsetDateTime createdAt,
                        OffsetDateTime paidAt, String shipCarrier, String shipNo, OffsetDateTime shippedAt,
                        OffsetDateTime cancelledAt, String cancelReason) {}

    private final JdbcClient jdbc;
    private final CatalogService catalog;
    private final StockService stock;
    private final MjosProperties props;

    public OrderService(JdbcClient jdbc, CatalogService catalog, StockService stock, MjosProperties props) {
        this.jdbc = jdbc;
        this.catalog = catalog;
        this.stock = stock;
        this.props = props;
    }

    // ------------------------------------------------------------ 입력
    @Transactional
    public Order create(NewOrder o) {
        if (o.channel() == null || !CHANNELS.containsKey(o.channel())) throw new BusinessException("채널을 골라주세요");
        if (o.customer() == null || o.customer().isBlank()) throw new BusinessException("고객을 적어주세요");
        if (o.items() == null || o.items().isEmpty()) throw new BusinessException("상품을 1개 이상 담아주세요");
        boolean prepaid = PREPAID.contains(o.channel());
        long id = jdbc.sql("insert into orders(channel, customer, due_date, paid_at) values (?,?,?,?) returning id")
                .params(o.channel(), o.customer().trim(), o.dueDate(), prepaid ? OffsetDateTime.now() : null)
                .query(Long.class).single();
        for (NewItem it : o.items()) {
            if (it.qty() <= 0) throw new BusinessException("수량은 1 이상이어야 해요");
            List<Long> colors = it.colors() == null ? List.of() : it.colors().stream().distinct().toList();
            if (colors.isEmpty()) throw new BusinessException("색을 1개 이상 골라주세요");
            if (colors.size() > MAX_COLORS) throw new BusinessException("한 품목에 색은 최대 " + MAX_COLORS + "개예요");
            var p = catalog.product(it.productId());
            long itemId = jdbc.sql("insert into order_items(order_id, product_id, qty, unit_price, engraving) values (?,?,?,?,?) returning id")
                    .params(id, p.id(), it.qty(), p.price(), blankToNull(it.engraving())).query(Long.class).single();
            int ord = 0;
            for (Long c : colors) {
                stock.filament(c);   // 없는 색이면 예외
                jdbc.sql("insert into order_item_colors(item_id, filament_id, ord) values (?,?,?)").params(itemId, c, ord++).update();
            }
        }
        return get(id);
    }

    @Transactional
    public Order confirmPayment(long id) {
        int n = jdbc.sql("update orders set paid_at = now() where id = ? and paid_at is null and cancelled_at is null").param(id).update();
        if (n == 0) throw new BusinessException("입금 대기 중인 주문이 아니에요");
        return get(id);
    }

    @Transactional
    public Order ship(long id, String carrier, String trackingNo) {
        if (carrier == null || carrier.isBlank()) throw new BusinessException("택배사를 골라주세요");
        if (trackingNo == null || trackingNo.isBlank()) throw new BusinessException("송장 번호를 적어주세요");
        if (get(id).stage() != Stage.MADE) throw new BusinessException("제작이 끝난 주문만 발송할 수 있어요");
        jdbc.sql("update orders set ship_carrier=?, ship_no=?, shipped_at=now() where id=? and shipped_at is null")
                .params(carrier.trim(), trackingNo.trim(), id).update();
        return get(id);
    }

    /**
     * 취소: 출력 중인 품목이 있으면 불가. 이미 출력된 품목의 부자재는 재고로 되돌리고, 필라멘트는 되돌리지 않는다.
     */
    @Transactional
    public Order cancel(long id, String reason) {
        Reasons.require(Reasons.Kind.ORDER_CANCEL, reason);
        Order o = get(id);
        if (o.stage() == Stage.CANCELLED || o.stage() == Stage.SHIPPED) throw new BusinessException("취소할 수 없는 주문이에요");
        if (o.items().stream().anyMatch(i -> i.status().equals("PRINTING"))) {
            throw new BusinessException("출력 중인 품목이 있어요. 출력 완료·실패를 먼저 처리해 주세요");
        }
        int n = jdbc.sql("update orders set cancelled_at = now(), cancel_reason = ? where id = ? and cancelled_at is null").params(reason, id).update();
        if (n == 0) throw new BusinessException("이미 취소된 주문이에요");
        Map<Long, Integer> parts = new LinkedHashMap<>();
        for (Item i : o.items()) {
            if (!i.status().equals("DONE")) continue;
            catalog.productParts(i.productId()).forEach(pp -> parts.merge(pp.partId(), pp.qty() * i.qty(), Integer::sum));
        }
        parts.forEach((partId, qty) -> stock.autoMove(StockService.ItemType.PART, partId, "ea", qty,
                "#" + id + " 취소 · 부자재 복구", "ORDER", id));
        return get(id);
    }

    // ------------------------------------------------------------ 조회
    public Order get(long id) {
        Head h = jdbc.sql("select * from orders where id = ?").param(id).query(Head.class).optional()
                .orElseThrow(() -> new BusinessException("주문 #" + id + "이 없어요"));
        return withItems(List.of(h)).get(0);
    }

    /** @param filter open(진행 중) / pay / make / ship / done(발송·취소) / all */
    public List<Order> list(String filter, String q) {
        List<Head> heads = jdbc.sql("select * from orders order by created_at desc limit 500").query(Head.class).list();
        String qq = q == null ? "" : q.trim().toLowerCase();
        return withItems(heads).stream()
                .filter(o -> switch (filter == null ? "open" : filter) {
                    case "pay" -> o.stage() == Stage.AWAITING_PAYMENT;
                    case "make" -> o.stage() == Stage.RECEIVED || o.stage() == Stage.MAKING;
                    case "ship" -> o.stage() == Stage.MADE;
                    case "all" -> true;
                    case "done" -> o.stage() == Stage.SHIPPED || o.stage() == Stage.CANCELLED;
                    default -> o.stage() != Stage.SHIPPED && o.stage() != Stage.CANCELLED;
                })
                .filter(o -> qq.isEmpty() || (o.customer() + " " + o.id() + " " + o.items().stream().map(Item::productName).reduce("", String::concat))
                        .toLowerCase().contains(qq))
                .toList();
    }

    /** 최근 고객 (주문 입력 2단계의 버튼) */
    public List<Customer> recentCustomers(int limit) {
        return jdbc.sql("""
                select customer, channel from (
                  select distinct on (customer) customer, channel, created_at from orders order by customer, created_at desc
                ) t order by created_at desc limit ?""").param(limit).query(Customer.class).list();
    }

    /** 최근 쓴 색 (색 선택 창 맨 위) */
    public List<Long> recentColors(int limit) {
        return jdbc.sql("""
                select c.filament_id from order_item_colors c join order_items i on i.id = c.item_id
                join filaments f on f.id = c.filament_id where not f.hidden
                group by c.filament_id order by max(i.id) desc limit ?""").param(limit).query(Long.class).list();
    }

    public MonthSales monthSales() {
        LocalDate first = LocalDate.now(props.zoneId()).withDayOfMonth(1);
        OffsetDateTime from = first.atStartOfDay(props.zoneId()).toOffsetDateTime();
        OffsetDateTime to = first.plusMonths(1).atStartOfDay(props.zoneId()).toOffsetDateTime();
        return jdbc.sql("""
                select count(distinct o.id) as orders, coalesce(sum(i.unit_price * i.qty), 0) as sales
                from orders o join order_items i on i.order_id = o.id
                where o.paid_at >= ? and o.paid_at < ? and o.cancelled_at is null""")
                .params(from, to).query(MonthSales.class).single();
    }

    // ------------------------------------------------------------ 내부
    private List<Order> withItems(List<Head> heads) {
        if (heads.isEmpty()) return List.of();
        List<Long> ids = heads.stream().map(Head::id).toList();
        Map<Long, List<Long>> colors = new HashMap<>();
        jdbc.sql("""
                select c.item_id, c.filament_id from order_item_colors c join order_items i on i.id = c.item_id
                where i.order_id in (:ids) order by c.item_id, c.ord""").param("ids", ids)
                .query((rs, n) -> Map.entry(rs.getLong(1), rs.getLong(2))).list()
                .forEach(e -> colors.computeIfAbsent(e.getKey(), k -> new ArrayList<>()).add(e.getValue()));
        Map<Long, List<Item>> items = new HashMap<>();
        jdbc.sql("""
                select i.order_id, i.id, i.product_id, p.name, i.qty, i.unit_price, i.engraving, i.status
                from order_items i join products p on p.id = i.product_id where i.order_id in (:ids) order by i.id""")
                .param("ids", ids)
                .query((rs, n) -> Map.entry(rs.getLong(1), new Item(rs.getLong(2), rs.getLong(3), rs.getString(4), rs.getInt(5),
                        rs.getInt(6), rs.getString(7), rs.getString(8), colors.getOrDefault(rs.getLong(2), List.of()))))
                .list().forEach(e -> items.computeIfAbsent(e.getKey(), k -> new ArrayList<>()).add(e.getValue()));
        return heads.stream().map(h -> new Order(h.id(), h.channel(), h.customer(), h.dueDate(), h.createdAt(), h.paidAt(),
                h.shipCarrier(), h.shipNo(), h.shippedAt(), h.cancelledAt(), h.cancelReason(), items.getOrDefault(h.id(), List.of()))).toList();
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
