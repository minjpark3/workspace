package com.mjos.report;

import com.mjos.ai.AiClient;
import com.mjos.config.MjosProperties;
import com.mjos.content.ContentService;
import com.mjos.core.TaskScheduleService;
import com.mjos.core.approval.ApprovalService;
import com.mjos.interior.InquiryService;
import com.mjos.printing.*;
import com.mjos.study.StudyService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 웹 대시보드(/board) 한 화면에 필요한 데이터를 한 번에 모은다. 읽기 전용. */
@Service
public class BoardService {

    public record Kpi(BigDecimal monthSales, BigDecimal monthNet, BigDecimal monthNetPerPrintHour, long monthOrders,
                      BigDecimal todaySales, long todayOrders, long activeOrders, double queueHours,
                      long pendingApprovals, long openInquiries, int studyGoalMin, int studyLoggedMin,
                      long reviewsDue, int reviewCap, BigDecimal aiSpentUsd, double aiBudgetUsd, boolean aiEnabled) {}

    public record DayPoint(LocalDate date, BigDecimal sales, BigDecimal net, long orders) {}

    public record SubjectProgress(long id, String name, LocalDate examDate, Long daysLeft, long unitsDone, long unitsTotal,
                                  int dailyGoalMin, int loggedTodayMin, String nextUnit) {}

    public record Board(OffsetDateTime generatedAt, Kpi kpi,
                        List<PrinterService.Printer> printers,
                        List<MaintenanceService.Item> maintenance,
                        List<DayPoint> sales30,
                        List<OrderService.Order> orders,
                        List<InventoryService.Stock> stock,
                        List<TaskScheduleService.Task> schedule,
                        List<TaskScheduleService.Task> overdue,
                        Map<String, Long> inquiryFunnel,
                        List<InquiryService.Inquiry> inquiries,
                        List<ContentService.Item> content,
                        List<SubjectProgress> study,
                        List<ApprovalService.Approval> approvals,
                        List<StudyService.Review> reviews,
                        List<CatalogService.ProductOption> products,
                        List<InquiryService.Inquiry> followupsToday) {}

    private final MjosProperties props;
    private final JdbcClient jdbc;
    private final PrinterService printers;
    private final MaintenanceService maintenance;
    private final OrderService orders;
    private final InventoryService inventory;
    private final ProfitService profit;
    private final TaskScheduleService tasks;
    private final InquiryService inquiries;
    private final ContentService content;
    private final StudyService study;
    private final ApprovalService approvals;
    private final AiClient ai;
    private final CatalogService catalog;

    public BoardService(MjosProperties props, JdbcClient jdbc, PrinterService printers, MaintenanceService maintenance,
                        OrderService orders, InventoryService inventory, ProfitService profit, TaskScheduleService tasks,
                        InquiryService inquiries, ContentService content, StudyService study,
                        ApprovalService approvals, AiClient ai, CatalogService catalog) {
        this.catalog = catalog;
        this.props = props;
        this.jdbc = jdbc;
        this.printers = printers;
        this.maintenance = maintenance;
        this.orders = orders;
        this.inventory = inventory;
        this.profit = profit;
        this.tasks = tasks;
        this.inquiries = inquiries;
        this.content = content;
        this.study = study;
        this.approvals = approvals;
        this.ai = ai;
    }

    public Board build() {
        var zone = props.zoneId();
        LocalDate today = LocalDate.now(zone);
        OffsetDateTime start = today.atStartOfDay(zone).toOffsetDateTime();

        var month = profit.thisMonth();
        var day = profit.today();
        var openInq = inquiries.open();
        Kpi kpi = new Kpi(month.sales(), month.net(), month.perPrintHour(), month.orders(),
                day.sales(), day.orders(), orders.activeOrders().size(), round1(orders.queueHours()),
                approvals.countOpen(null), openInq.size(), study.dailyGoal(), study.minutesOn(today),
                study.backlog(), props.study().dailyReviewCap(),
                ai.enabled() ? ai.spentThisMonthUsd() : BigDecimal.ZERO, props.ai().monthlyBudgetUsd(), ai.enabled());

        Map<String, Long> funnel = new LinkedHashMap<>();
        for (String s : InquiryService.STATUSES) funnel.put(s, 0L);
        jdbc.sql("select status, count(*) from inquiries group by status")
                .query((rs, i) -> Map.entry(rs.getString(1), rs.getLong(2))).list()
                .forEach(e -> funnel.put(e.getKey(), e.getValue()));

        return new Board(OffsetDateTime.now(zone), kpi,
                printers.all(), maintenance.all(), sales30(today),
                orders.activeOrders(), inventory.all(),
                tasks.openBetween(start, start.plusDays(14)), tasks.overdue(start),
                funnel, openInq, content.pipeline(), subjects(today), approvals.open(),
                study.todayReviews(), catalog.productOptions(),
                inquiries.followupsDueBy(start.plusDays(1)));
    }

    private List<DayPoint> sales30(LocalDate today) {
        return jdbc.sql("""
                select d::date as date,
                       coalesce(sum(o.sales_amount), 0) as sales,
                       coalesce(sum(o.sales_amount - o.material_cost - o.packaging_cost - o.electricity_cost
                                    - o.shipping_cost - o.platform_fee), 0) as net,
                       count(o.id) as orders
                from generate_series(cast(? as date) - 29, cast(? as date), interval '1 day') d
                left join orders o on o.status <> 'CANCELLED'
                     and (o.created_at at time zone ?)::date = d::date
                group by d order by d""")
                .params(today, today, props.zoneId().getId())
                .query(DayPoint.class).list();
    }

    private List<SubjectProgress> subjects(LocalDate today) {
        return study.subjects().stream().map(s -> {
            long[] u = jdbc.sql("select count(*) filter (where done), count(*) from study_units where subject_id=?")
                    .param(s.id()).query((rs, i) -> new long[]{rs.getLong(1), rs.getLong(2)}).single();
            int logged = jdbc.sql("select coalesce(sum(minutes),0) from study_logs where subject_id=? and log_date=?")
                    .params(s.id(), today).query(Integer.class).single();
            String next = jdbc.sql("select name from study_units where subject_id=? and not done order by sort_order limit 1")
                    .param(s.id()).query(String.class).optional().orElse(null);
            Long left = s.examDate() == null ? null : ChronoUnit.DAYS.between(today, s.examDate());
            return new SubjectProgress(s.id(), s.name(), s.examDate(), left, u[0], u[1], s.dailyGoalMin(), logged, next);
        }).toList();
    }

    private static double round1(double v) {
        return Math.round(v * 10) / 10.0;
    }
}
