package com.mjos.printing;

import com.mjos.config.MjosProperties;
import com.mjos.core.BusinessException;
import com.mjos.core.Domain;
import com.mjos.core.Fmt;
import com.mjos.core.Idempotency;
import com.mjos.core.TaskScheduleService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Positive;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

@Service
public class OrderService {

    public record NewItem(@NotBlank String sku, @Positive int quantity, BigDecimal unitPrice,
                          String optionText, String filamentCode) {}

    public record NewOrder(String idempotencyKey, @NotBlank String channel, String externalOrderId, String customerName,
                           LocalDate dueDate, BigDecimal shippingCost, BigDecimal salesAmount,
                           @NotEmpty @Valid List<NewItem> items, String memo) {}

    public record Created(long orderId, boolean duplicate, LocalDate estimatedShipDate, String message) {}

    public record Order(long id, String channel, String externalOrderId, String customerName, String status,
                        LocalDate dueDate, LocalDate estimatedShipDate, BigDecimal salesAmount, int printMinutes,
                        String itemsText) {}

    private static final String ORDER_SQL = """
            select o.id, o.channel, o.external_order_id, o.customer_name, o.status, o.due_date, o.estimated_ship_date,
                   o.sales_amount, o.print_minutes,
                   string_agg(p.name || ' x' || i.quantity || coalesce(' ' || i.option_text, ''), ', ') as items_text
            from orders o left join order_items i on i.order_id = o.id left join products p on p.id = i.product_id
            %s group by o.id %s""";

    private final JdbcClient jdbc;
    private final CatalogService catalog;
    private final InventoryService inventory;
    private final PrinterService printers;
    private final TaskScheduleService tasks;
    private final Idempotency idempotency;
    private final MjosProperties props;

    public OrderService(JdbcClient jdbc, CatalogService catalog, InventoryService inventory, PrinterService printers,
                        TaskScheduleService tasks, Idempotency idempotency, MjosProperties props) {
        this.jdbc = jdbc;
        this.catalog = catalog;
        this.inventory = inventory;
        this.printers = printers;
        this.tasks = tasks;
        this.idempotency = idempotency;
        this.props = props;
    }

    @Transactional
    public Created create(NewOrder req) {
        if (req.idempotencyKey() != null && !idempotency.claim(req.idempotencyKey(), "order")) {
            long existing = jdbc.sql("select id from orders where idempotency_key = ?").param(req.idempotencyKey())
                    .query(Long.class).optional().orElse(-1L);
            return new Created(existing, true, null, "이미 등록된 주문입니다 (#" + existing + ")");
        }

        // 1) 상품·BOM 해석 + 원가 추정
        record Resolved(NewItem item, CatalogService.Product product, List<CatalogService.BomRow> bom, Long filamentOverrideId,
                        BigDecimal filamentOverrideCost) {}
        List<Resolved> resolved = new ArrayList<>();
        List<CostCalculator.ItemSpec> specs = new ArrayList<>();
        BigDecimal sales = BigDecimal.ZERO;
        for (NewItem it : req.items()) {
            var product = catalog.productBySku(it.sku());
            var bom = catalog.bom(product.id());
            Long overrideId = null;
            BigDecimal overrideCost = null;
            if (it.filamentCode() != null && !it.filamentCode().isBlank()) {
                var m = catalog.material(it.filamentCode());
                overrideId = m.id();
                overrideCost = m.unitCost();
            }
            final BigDecimal oc = overrideCost;
            var lines = bom.stream().map(b -> new CostCalculator.BomLine(b.qtyPerUnit(), b.isFilament(),
                    b.isFilament() && oc != null ? oc : b.unitCost())).toList();
            specs.add(new CostCalculator.ItemSpec(it.quantity(), product.printMinutes(), product.packagingCost(), product.lossFactor(), lines));
            BigDecimal unitPrice = it.unitPrice() != null ? it.unitPrice() : product.price();
            sales = sales.add(unitPrice.multiply(BigDecimal.valueOf(it.quantity())));
            resolved.add(new Resolved(it, product, bom, overrideId, overrideCost));
        }
        if (req.salesAmount() != null) sales = req.salesAmount();
        BigDecimal shipping = req.shippingCost() == null ? BigDecimal.ZERO : req.shippingCost();
        var cost = CostCalculator.estimate(specs, sales, shipping, props.printing().feeRate(req.channel()),
                printers.avgPowerWatts(), props.printing().electricityKrwPerKwh());

        // 2) 예상 출고일
        LocalDate today = LocalDate.now(props.zoneId());
        LocalDate eta = EtaCalculator.estimate(runningRemaining(), queuedMinutes(), cost.printMinutes(),
                props.printing().dailyPrintHours(), props.printing().bufferDays(), today);

        // 3) 저장
        long orderId = jdbc.sql("""
                insert into orders(channel, external_order_id, customer_name, due_date, estimated_ship_date, sales_amount,
                  shipping_cost, platform_fee, material_cost, packaging_cost, electricity_cost, print_minutes, memo, idempotency_key)
                values (?,?,?,?,?,?,?,?,?,?,?,?,?,?) returning id""")
                .params(req.channel().toLowerCase(), req.externalOrderId(), req.customerName(), req.dueDate(), eta,
                        cost.sales(), cost.shipping(), cost.platformFee(), cost.material(), cost.packaging(),
                        cost.electricity(), cost.printMinutes(), req.memo(), req.idempotencyKey())
                .query(Long.class).single();

        // 4) 주문 품목 + 예약 재고
        for (Resolved r : resolved) {
            BigDecimal unitPrice = r.item().unitPrice() != null ? r.item().unitPrice() : r.product().price();
            jdbc.sql("insert into order_items(order_id, product_id, quantity, unit_price, option_text, filament_material_id) values (?,?,?,?,?,?)")
                    .params(orderId, r.product().id(), r.item().quantity(), unitPrice, r.item().optionText(), r.filamentOverrideId())
                    .update();
            for (var b : r.bom()) {
                long materialId = b.isFilament() && r.filamentOverrideId() != null ? r.filamentOverrideId() : b.materialId();
                BigDecimal factor = b.isFilament() ? r.product().lossFactor() : BigDecimal.ONE;
                BigDecimal qty = b.qtyPerUnit().multiply(BigDecimal.valueOf(r.item().quantity())).multiply(factor);
                inventory.reserve(materialId, orderId, qty, "주문 #" + orderId + " 예약");
            }
        }
        if (req.idempotencyKey() != null) idempotency.attachResult(req.idempotencyKey(), "order:" + orderId);

        // 5) 일정
        LocalDate deadline = req.dueDate() != null ? req.dueDate() : eta;
        String title = "출고 마감 주문#" + orderId + " " + summaryOf(resolved.stream().map(r -> r.product().name() + " x" + r.item().quantity()).toList());
        tasks.upsertForRef(Domain.PRINTING, "ORDER", orderId, title, "채널: " + req.channel(), null, deadline, 2);

        // 6) 결과 메시지
        StringBuilder msg = new StringBuilder("🧾 주문 #" + orderId + " 등록 (" + req.channel() + ")\n");
        resolved.forEach(r -> msg.append("- ").append(r.product().name()).append(" x").append(r.item().quantity())
                .append(r.item().optionText() == null ? "" : " " + r.item().optionText()).append('\n'));
        msg.append("매출 ").append(Fmt.won(cost.sales())).append(" · 예상 순이익 ").append(Fmt.won(cost.net())).append('\n');
        msg.append("출력 ").append(Fmt.minutes(cost.printMinutes())).append(" · 예상 출고일 ").append(eta);
        if (req.dueDate() != null && eta.isAfter(req.dueDate())) msg.append("\n⚠️ 납기(").append(req.dueDate()).append(")보다 늦을 수 있어요!");
        var shortages = inventory.shortages();
        if (!shortages.isEmpty()) msg.append("\n⚠️ 재고 부족: ").append(inventory.shortageLine());
        return new Created(orderId, false, eta, msg.toString());
    }

    private static String summaryOf(List<String> parts) {
        String s = String.join(", ", parts);
        return s.length() > 80 ? s.substring(0, 80) + "…" : s;
    }

    public List<Integer> runningRemaining() {
        return printers.all().stream()
                .map(p -> "PRINTING".equals(p.status()) || "PAUSED".equals(p.status()) ? p.remainingMin() : 0)
                .toList();
    }

    public long queuedMinutes() {
        return jdbc.sql("select coalesce(sum(print_minutes),0) from orders where status = 'RECEIVED'").query(Long.class).single();
    }

    public double queueHours() {
        return EtaCalculator.queueHours(runningRemaining(), queuedMinutes());
    }

    /** 출력 완료 → 예약 재고를 실제 차감으로 전환 */
    @Transactional
    public String markPrinted(long id) {
        int n = jdbc.sql("update orders set status='PRINTED', updated_at=now() where id=? and status='RECEIVED'").param(id).update();
        if (n == 0) throw new BusinessException("주문 #" + id + "는 '접수' 상태가 아닙니다");
        inventory.consumeOrder(id);
        return "🖨 주문 #" + id + " 출력 완료 처리 — 예약 재고를 실제 차감했습니다. 발송 후 /order ship " + id;
    }

    @Transactional
    public String ship(long id) {
        int n = jdbc.sql("update orders set status='SHIPPED', shipped_at=now(), updated_at=now() where id=? and status in ('RECEIVED','PRINTED')").param(id).update();
        if (n == 0) throw new BusinessException("주문 #" + id + "는 발송할 수 없는 상태입니다");
        // 출력 완료 처리 없이 바로 발송한 경우에도 재고는 차감
        inventory.consumeOrder(id);
        tasks.closeForRef("ORDER", id, false);
        return "🚚 주문 #" + id + " 발송 완료";
    }

    /** 승인 후 실행 (OrderCancelHandler) */
    @Transactional
    public String cancel(long id) {
        int n = jdbc.sql("update orders set status='CANCELLED', updated_at=now() where id=? and status in ('RECEIVED','PRINTED')").param(id).update();
        if (n == 0) throw new BusinessException("주문 #" + id + "는 취소할 수 없는 상태입니다");
        inventory.releaseOrder(id);
        tasks.closeForRef("ORDER", id, true);
        return "🗑 주문 #" + id + " 취소 — 예약 재고 해제, 캘린더 일정 삭제";
    }

    public Order get(long id) {
        return jdbc.sql(ORDER_SQL.formatted("where o.id = ?", "")).param(id).query(Order.class).optional()
                .orElseThrow(() -> new BusinessException("주문 #" + id + " 없음"));
    }

    public List<Order> activeOrders() {
        return jdbc.sql(ORDER_SQL.formatted("where o.status in ('RECEIVED','PRINTED')", "order by coalesce(o.due_date, o.estimated_ship_date), o.id"))
                .query(Order.class).list();
    }

    public long countCreatedSince(java.time.OffsetDateTime since) {
        return jdbc.sql("select count(*) from orders where created_at >= ?").param(since).query(Long.class).single();
    }

    public String text() {
        var list = activeOrders();
        if (list.isEmpty()) return "🧾 진행 중인 주문 없음\n신규: /order new SKU 수량 [필라멘트코드] [납기 YYYY-MM-DD]";
        StringBuilder sb = new StringBuilder("🧾 진행 주문 " + list.size() + "건 (대기열 " + String.format("%.1f", queueHours()) + "시간)\n");
        for (Order o : list) {
            sb.append("\n#").append(o.id()).append(" [").append("RECEIVED".equals(o.status()) ? "접수" : "출력완료").append("] ")
                    .append(o.itemsText()).append("\n   ")
                    .append(o.dueDate() != null ? "납기 " + o.dueDate() + " · " : "")
                    .append("예상출고 ").append(o.estimatedShipDate());
        }
        return sb.toString();
    }
}
