package com.mjos.printing;

import com.mjos.core.BusinessException;
import com.mjos.core.Reasons;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.*;

/**
 * 출력 작업: 프린터 하나에 여러 주문의 품목을 올리고, 색별 사용량(Bambu Studio 값)을 적고 시작한다.
 *  - 완료: 품목 완성, 색별 g 만큼 필라멘트 차감, 상품의 부자재 차감 (모두 자동 기록)
 *  - 실패: 멈춘 지점(%)만큼 필라멘트 차감, 품목은 다시 대기
 *  - 취소: 재료는 그대로, 품목은 다시 대기
 */
@Service
public class PrintService {

    public static final List<String> PRINTERS = List.of("P1S", "X2D", "A1");
    public static final List<Integer> FAIL_POINTS = List.of(25, 50, 75, 100);

    public record WaitingItem(long itemId, long orderId, String customer, String productName, int qty, String engraving,
                              List<Long> colors, java.time.LocalDate dueDate) {}

    public record Job(long id, String printer, String status, OffsetDateTime startedAt, OffsetDateTime endedAt,
                      String failReason, Integer failPct, Map<Long, Integer> usage, List<JobItem> items) {}

    public record JobItem(long itemId, long orderId, String productName, int qty) {}

    private final JdbcClient jdbc;
    private final StockService stock;
    private final CatalogService catalog;

    public PrintService(JdbcClient jdbc, StockService stock, CatalogService catalog) {
        this.jdbc = jdbc;
        this.stock = stock;
        this.catalog = catalog;
    }

    // ------------------------------------------------------------ 조회
    /** 출력 대기 품목: 입금된(접수·제작 중) 주문의 WAIT 품목, 납기 빠른 순 */
    public List<WaitingItem> waiting() {
        List<WaitingItem> base = jdbc.sql("""
                select i.id as item_id, o.id as order_id, o.customer, p.name as product_name, i.qty, i.engraving, o.due_date
                from order_items i join orders o on o.id = i.order_id join products p on p.id = i.product_id
                where i.status = 'WAIT' and o.paid_at is not null and o.cancelled_at is null and o.shipped_at is null
                order by o.due_date nulls last, o.id, i.id""")
                .query((rs, n) -> new WaitingItem(rs.getLong("item_id"), rs.getLong("order_id"), rs.getString("customer"),
                        rs.getString("product_name"), rs.getInt("qty"), rs.getString("engraving"), List.of(),
                        rs.getObject("due_date", java.time.LocalDate.class)))
                .list();
        return base.stream().map(w -> new WaitingItem(w.itemId(), w.orderId(), w.customer(), w.productName(), w.qty(),
                w.engraving(), colorsOf(w.itemId()), w.dueDate())).toList();
    }

    public List<Job> running() {
        return jobs("status = 'RUNNING'");
    }

    public Job job(long id) {
        return jobs("id = " + id).stream().findFirst().orElseThrow(() -> new BusinessException("출력 작업이 없어요"));
    }

    public Set<String> busyPrinters() {
        return new HashSet<>(jdbc.sql("select printer from print_jobs where status = 'RUNNING'").query(String.class).list());
    }

    /** 색별 예상 사용량: 상품의 1개당 예상 g × 수량 × 1.1(손실) 을 품목의 색 수로 나눔. 출력 준비 창에 미리 채운다. */
    public Map<Long, Integer> estimate(List<Long> itemIds) {
        Map<Long, Double> per = new LinkedHashMap<>();
        for (long itemId : itemIds) {
            var row = jdbc.sql("select i.qty, p.grams_est from order_items i join products p on p.id = i.product_id where i.id = ?")
                    .param(itemId).query((rs, n) -> new int[]{rs.getInt(1), rs.getInt(2)}).optional()
                    .orElseThrow(() -> new BusinessException("품목이 없어요"));
            List<Long> colors = colorsOf(itemId);
            double g = row[0] * row[1] * 1.1 / Math.max(1, colors.size());
            colors.forEach(c -> per.merge(c, g, Double::sum));
        }
        Map<Long, Integer> out = new LinkedHashMap<>();
        per.forEach((k, v) -> out.put(k, (int) Math.round(v)));
        return out;
    }

    // ------------------------------------------------------------ 시작·완료·실패·취소
    @Transactional
    public Job start(String printer, List<Long> itemIds, Map<Long, Integer> usage) {
        if (!PRINTERS.contains(printer)) throw new BusinessException("프린터를 골라주세요");
        if (itemIds == null || itemIds.isEmpty()) throw new BusinessException("올릴 품목을 골라주세요");
        Set<Long> colors = new LinkedHashSet<>();
        for (long itemId : new LinkedHashSet<>(itemIds)) {
            var ok = jdbc.sql("""
                    select count(*) from order_items i join orders o on o.id = i.order_id
                    where i.id = ? and i.status = 'WAIT' and o.paid_at is not null and o.cancelled_at is null and o.shipped_at is null""")
                    .param(itemId).query(Long.class).single();
            if (ok == 0) throw new BusinessException("출력할 수 없는 품목이 섞여 있어요 (입금 전·이미 출력 중·취소된 주문)");
            colors.addAll(colorsOf(itemId));
        }
        if (colors.size() > OrderService.MAX_COLORS) throw new BusinessException("한 판에 색은 최대 " + OrderService.MAX_COLORS + "개예요 (지금 " + colors.size() + "개)");
        if (usage == null) usage = Map.of();
        for (var e : usage.entrySet()) {
            if (!colors.contains(e.getKey())) throw new BusinessException("올린 품목에 없는 색의 사용량이 있어요");
            if (e.getValue() == null || e.getValue() < 0) throw new BusinessException("사용량은 0g 이상이어야 해요");
        }
        long jobId;
        try {
            jobId = jdbc.sql("insert into print_jobs(printer) values (?) returning id").param(printer).query(Long.class).single();
        } catch (DuplicateKeyException e) {
            throw new BusinessException(printer + "는 이미 출력 중이에요");
        }
        for (long itemId : new LinkedHashSet<>(itemIds)) {
            int n = jdbc.sql("update order_items set status = 'PRINTING' where id = ? and status = 'WAIT'").param(itemId).update();
            if (n == 0) throw new BusinessException("다른 곳에서 먼저 출력을 시작한 품목이 있어요");
            jdbc.sql("insert into print_job_items(job_id, item_id) values (?,?)").params(jobId, itemId).update();
        }
        for (Long c : colors) {
            jdbc.sql("insert into print_job_usage(job_id, filament_id, grams) values (?,?,?)").params(jobId, c, usage.getOrDefault(c, 0)).update();
        }
        return job(jobId);
    }

    @Transactional
    public Job complete(long jobId) {
        Job j = endRunning(jobId, "DONE", null, null);
        jdbc.sql("update order_items set status = 'DONE' where id in (select item_id from print_job_items where job_id = ?)").param(jobId).update();
        String tag = j.printer() + " 출력 완료 " + orderTags(j);
        j.usage().forEach((filamentId, g) -> stock.autoMove(StockService.ItemType.FILAMENT, filamentId, "g", -g, tag, "PRINT_JOB", jobId));
        Map<Long, Integer> parts = new LinkedHashMap<>();
        for (JobItem it : j.items()) {
            long productId = jdbc.sql("select product_id from order_items where id = ?").param(it.itemId()).query(Long.class).single();
            catalog.productParts(productId).forEach(pp -> parts.merge(pp.partId(), pp.qty() * it.qty(), Integer::sum));
        }
        parts.forEach((partId, qty) -> stock.autoMove(StockService.ItemType.PART, partId, "ea", -qty, tag, "PRINT_JOB", jobId));
        return job(jobId);
    }

    @Transactional
    public Job fail(long jobId, int stoppedAtPct, String reason) {
        Reasons.require(Reasons.Kind.PRINT_FAIL, reason);
        if (!FAIL_POINTS.contains(stoppedAtPct)) throw new BusinessException("멈춘 지점을 골라주세요");
        Job j = endRunning(jobId, "FAILED", reason, stoppedAtPct);
        jdbc.sql("update order_items set status = 'WAIT' where id in (select item_id from print_job_items where job_id = ?)").param(jobId).update();
        String tag = j.printer() + " 출력 실패 · " + reason + " (" + stoppedAtPct + "%)";
        j.usage().forEach((filamentId, g) -> stock.autoMove(StockService.ItemType.FILAMENT, filamentId, "g",
                -(int) Math.round(g * stoppedAtPct / 100.0), tag, "PRINT_JOB", jobId));
        return job(jobId);
    }

    @Transactional
    public Job cancel(long jobId) {
        endRunning(jobId, "CANCELLED", null, null);
        jdbc.sql("update order_items set status = 'WAIT' where id in (select item_id from print_job_items where job_id = ?)").param(jobId).update();
        return job(jobId);
    }

    // ------------------------------------------------------------ 내부
    private Job endRunning(long jobId, String status, String reason, Integer pct) {
        int n = jdbc.sql("update print_jobs set status = ?, ended_at = now(), fail_reason = ?, fail_pct = ? where id = ? and status = 'RUNNING'")
                .params(status, reason, pct, jobId).update();
        if (n == 0) throw new BusinessException("진행 중인 출력이 아니에요 (이미 처리됨)");
        return job(jobId);
    }

    private List<Long> colorsOf(long itemId) {
        return jdbc.sql("select filament_id from order_item_colors where item_id = ? order by ord").param(itemId).query(Long.class).list();
    }

    private static String orderTags(Job j) {
        return "#" + String.join(",#", j.items().stream().map(i -> String.valueOf(i.orderId())).distinct().toList());
    }

    private List<Job> jobs(String where) {
        return jdbc.sql("select id, printer, status, started_at, ended_at, fail_reason, fail_pct from print_jobs where " + where + " order by id desc")
                .query((rs, n) -> {
                    long id = rs.getLong("id");
                    Map<Long, Integer> usage = new LinkedHashMap<>();
                    jdbc.sql("select filament_id, grams from print_job_usage where job_id = ? order by filament_id").param(id)
                            .query((r, k) -> Map.entry(r.getLong(1), r.getInt(2))).list().forEach(e -> usage.put(e.getKey(), e.getValue()));
                    List<JobItem> items = jdbc.sql("""
                            select i.id as item_id, i.order_id, p.name as product_name, i.qty from print_job_items ji
                            join order_items i on i.id = ji.item_id join products p on p.id = i.product_id where ji.job_id = ? order by i.id""")
                            .param(id).query(JobItem.class).list();
                    return new Job(id, rs.getString("printer"), rs.getString("status"), rs.getObject("started_at", OffsetDateTime.class),
                            rs.getObject("ended_at", OffsetDateTime.class), rs.getString("fail_reason"),
                            (Integer) rs.getObject("fail_pct"), usage, items);
                }).list();
    }
}
