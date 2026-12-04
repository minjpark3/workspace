package com.mjos.printing;

import com.mjos.core.BusinessException;
import com.mjos.core.Reasons;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 3D 영역 API (웹앱이 쓰는 그대로).
 *  GET  /api/3d               화면에 필요한 것 한 번에 (주문·출력·재고·상품·사유 목록)
 *  주문  POST /api/3d/orders, /orders/{id}/pay, /ship, /cancel
 *  출력  POST /api/3d/print/estimate, /print/start, /print/{jobId}/done, /fail, /cancel
 *  재고  GET  /api/3d/stock/{type}/{id}/history, POST /in, /out, /api/3d/stock/moves/{id}/undo
 *  등록  POST·PUT /api/3d/catalog/{filaments|parts|products}[/{id}], POST /api/3d/catalog/{kind}/{id}/hide
 */
@RestController
@RequestMapping("/api/3d")
public class PrintingController {

    public record State(List<OrderService.Order> orders, List<PrintService.Job> jobs, List<PrintService.WaitingItem> waiting,
                        List<StockService.FilamentStock> filaments, List<StockService.PartStock> parts,
                        List<CatalogService.Product> products, List<CatalogService.ColorRef> colors,
                        List<OrderService.Customer> recentCustomers, List<Long> recentColors, OrderService.MonthSales sales,
                        Map<String, String> channels, List<String> printers, List<Integer> failPoints,
                        Map<Reasons.Kind, List<String>> reasons) {}

    public record Ship(String carrier, String no) {}
    public record Reason(String reason) {}
    public record ItemIds(List<Long> itemIds) {}
    public record Start(String printer, List<Long> itemIds, Map<Long, Integer> usage) {}
    public record Fail(Integer pct, String reason) {}
    public record Qty(String unit, Integer qty, String reason) {}
    public record Id(long id) {}

    private final OrderService orders;
    private final PrintService print;
    private final StockService stock;
    private final CatalogService catalog;

    public PrintingController(OrderService orders, PrintService print, StockService stock, CatalogService catalog) {
        this.orders = orders;
        this.print = print;
        this.stock = stock;
        this.catalog = catalog;
    }

    @GetMapping
    public State state() {
        return new State(orders.list("all", null), print.running(), print.waiting(), stock.filaments(), stock.parts(),
                catalog.products(), catalog.allColors(), orders.recentCustomers(6), orders.recentColors(6), orders.monthSales(),
                OrderService.CHANNELS, PrintService.PRINTERS, PrintService.FAIL_POINTS, Reasons.LIST);
    }

    // ------------------------------------------------------------ 주문
    @PostMapping("/orders")
    public OrderService.Order create(@RequestBody OrderService.NewOrder o) {
        return orders.create(o);
    }

    @PostMapping("/orders/{id}/pay")
    public OrderService.Order pay(@PathVariable long id) {
        return orders.confirmPayment(id);
    }

    @PostMapping("/orders/{id}/ship")
    public OrderService.Order ship(@PathVariable long id, @RequestBody Ship s) {
        return orders.ship(id, s.carrier(), s.no());
    }

    @PostMapping("/orders/{id}/cancel")
    public OrderService.Order cancel(@PathVariable long id, @RequestBody Reason r) {
        return orders.cancel(id, r.reason());
    }

    // ------------------------------------------------------------ 출력
    @PostMapping("/print/estimate")
    public Map<Long, Integer> estimate(@RequestBody ItemIds r) {
        return print.estimate(r.itemIds());
    }

    @PostMapping("/print/start")
    public PrintService.Job start(@RequestBody Start s) {
        return print.start(s.printer(), s.itemIds(), s.usage());
    }

    @PostMapping("/print/{jobId}/done")
    public PrintService.Job done(@PathVariable long jobId) {
        return print.complete(jobId);
    }

    @PostMapping("/print/{jobId}/fail")
    public PrintService.Job fail(@PathVariable long jobId, @RequestBody Fail f) {
        return print.fail(jobId, f.pct() == null ? 0 : f.pct(), f.reason());
    }

    @PostMapping("/print/{jobId}/cancel")
    public PrintService.Job cancelJob(@PathVariable long jobId) {
        return print.cancel(jobId);
    }

    // ------------------------------------------------------------ 재고
    @GetMapping("/stock/{type}/{id}/history")
    public List<StockService.Move> history(@PathVariable String type, @PathVariable long id) {
        return stock.history(type(type), id);
    }

    @PostMapping("/stock/{type}/{id}/in")
    public StockService.Move in(@PathVariable String type, @PathVariable long id, @RequestBody Qty q) {
        return stock.stockIn(type(type), id, q.unit(), q.qty() == null ? 0 : q.qty());
    }

    @PostMapping("/stock/{type}/{id}/out")
    public StockService.Move out(@PathVariable String type, @PathVariable long id, @RequestBody Qty q) {
        return stock.stockOut(type(type), id, q.unit(), q.qty() == null ? 0 : q.qty(), q.reason());
    }

    @PostMapping("/stock/moves/{moveId}/undo")
    public StockService.Move undo(@PathVariable long moveId, @RequestBody Reason r) {
        return stock.undo(moveId, r.reason());
    }

    private static StockService.ItemType type(String t) {
        try {
            return StockService.ItemType.valueOf(t.toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new BusinessException("알 수 없는 재고 종류");
        }
    }

    // ------------------------------------------------------------ 등록·수정·숨기기
    @PostMapping("/catalog/filaments")
    public Id createFilament(@RequestBody CatalogService.FilamentForm f) {
        return new Id(catalog.createFilament(f));
    }

    @PutMapping("/catalog/filaments/{id}")
    public Id updateFilament(@PathVariable long id, @RequestBody CatalogService.FilamentForm f) {
        catalog.updateFilament(id, f);
        return new Id(id);
    }

    @PostMapping("/catalog/parts")
    public Id createPart(@RequestBody CatalogService.PartForm f) {
        return new Id(catalog.createPart(f));
    }

    @PutMapping("/catalog/parts/{id}")
    public Id updatePart(@PathVariable long id, @RequestBody CatalogService.PartForm f) {
        catalog.updatePart(id, f);
        return new Id(id);
    }

    @PostMapping("/catalog/products")
    public Id createProduct(@RequestBody CatalogService.ProductForm f) {
        return new Id(catalog.createProduct(f));
    }

    @PutMapping("/catalog/products/{id}")
    public Id updateProduct(@PathVariable long id, @RequestBody CatalogService.ProductForm f) {
        catalog.updateProduct(id, f);
        return new Id(id);
    }

    @PostMapping("/catalog/{kind}/{id}/hide")
    public Id hide(@PathVariable String kind, @PathVariable long id) {
        catalog.hide(kind, id);
        return new Id(id);
    }
}
