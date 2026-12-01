package com.mjos.printing;

import com.mjos.core.Notifier;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api")
public class PrintingController {

    private final CatalogService catalog;
    private final OrderService orders;
    private final InventoryService inventory;
    private final PrinterService printers;
    private final ProfitService profit;
    private final Notifier notifier;

    public PrintingController(CatalogService catalog, OrderService orders, InventoryService inventory,
                              PrinterService printers, ProfitService profit, Notifier notifier) {
        this.catalog = catalog;
        this.orders = orders;
        this.inventory = inventory;
        this.printers = printers;
        this.profit = profit;
        this.notifier = notifier;
    }

    /** n8n이 주문 메일·웹훅을 파싱해서 호출. idempotencyKey 필수 권장 (예: smartstore:2026120112345). */
    @PostMapping("/ingest/orders")
    public OrderService.Created ingestOrder(@Valid @RequestBody OrderService.NewOrder req) {
        var created = orders.create(req);
        if (!created.duplicate()) notifier.send("🔔 신규 주문 자동 등록\n" + created.message());
        return created;
    }

    @PostMapping("/materials")
    public Map<String, Long> material(@Valid @RequestBody CatalogService.MaterialReq req) {
        return Map.of("id", catalog.upsertMaterial(req));
    }

    @PostMapping("/products")
    public Map<String, Long> product(@Valid @RequestBody CatalogService.ProductReq req) {
        return Map.of("id", catalog.upsertProduct(req));
    }

    @GetMapping("/products")
    public List<CatalogService.Product> products() {
        return catalog.products();
    }

    public record ReceiveReq(String code, BigDecimal qty, BigDecimal unitCost) {}

    @PostMapping("/stock/receive")
    public Map<String, String> receive(@RequestBody ReceiveReq req) {
        return Map.of("message", inventory.receive(req.code(), req.qty(), req.unitCost()));
    }

    @GetMapping("/stock")
    public List<InventoryService.Stock> stock() {
        return inventory.all();
    }

    @GetMapping("/orders")
    public List<OrderService.Order> activeOrders() {
        return orders.activeOrders();
    }

    @GetMapping("/printers")
    public List<PrinterService.Printer> printers() {
        return printers.all();
    }

    @GetMapping("/profit")
    public Map<String, ProfitService.Summary> profit() {
        return Map.of("today", profit.today(), "month", profit.thisMonth());
    }
}
