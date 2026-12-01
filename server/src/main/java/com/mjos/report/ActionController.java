package com.mjos.report;

import com.mjos.config.MjosProperties;
import com.mjos.content.ContentService;
import com.mjos.interior.InquiryService;
import com.mjos.printing.*;
import com.mjos.study.StudyService;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;

/** 대시보드에서 누르는 버튼·폼이 호출하는 API. 텔레그램 명령과 같은 서비스를 쓴다. */
@RestController
@RequestMapping("/api")
public class ActionController {

    private final OrderService orders;
    private final InventoryService inventory;
    private final PrintingRequests requests;
    private final MaintenanceService maintenance;
    private final InquiryService inquiries;
    private final ContentService content;
    private final StudyService study;
    private final MjosProperties props;

    public ActionController(OrderService orders, InventoryService inventory, PrintingRequests requests,
                            MaintenanceService maintenance, InquiryService inquiries, ContentService content,
                            StudyService study, MjosProperties props) {
        this.orders = orders;
        this.inventory = inventory;
        this.requests = requests;
        this.maintenance = maintenance;
        this.inquiries = inquiries;
        this.content = content;
        this.study = study;
        this.props = props;
    }

    private static Map<String, String> msg(String m) {
        return Map.of("message", m);
    }

    // ---------------- 3D
    public record OrderReq(String sku, int quantity, String filamentCode, LocalDate dueDate, String channel,
                           String customerName, BigDecimal unitPrice, BigDecimal shippingCost) {}

    @PostMapping("/orders")
    public Map<String, String> createOrder(@RequestBody OrderReq r) {
        String fil = r.filamentCode() == null || r.filamentCode().isBlank() ? null : r.filamentCode();
        var created = orders.create(new OrderService.NewOrder(null, r.channel() == null ? "direct" : r.channel(), null,
                r.customerName(), r.dueDate(), r.shippingCost(), null,
                List.of(new OrderService.NewItem(r.sku(), r.quantity(), r.unitPrice(), null, fil)), null));
        return msg(created.message());
    }

    @PostMapping("/orders/{id}/printed")
    public Map<String, String> printed(@PathVariable long id) {
        return msg(orders.markPrinted(id));
    }

    @PostMapping("/orders/{id}/ship")
    public Map<String, String> ship(@PathVariable long id) {
        return msg(orders.ship(id));
    }

    @PostMapping("/orders/{id}/cancel")
    public Map<String, String> cancel(@PathVariable long id) {
        long aid = requests.requestCancel(id);
        return msg("취소 승인 요청 #" + aid + "을 만들었어요. 승인하면 취소됩니다.");
    }

    public record AdjustReq(String code, BigDecimal delta, String reason) {}

    @PostMapping("/stock/adjust")
    public Map<String, String> adjust(@RequestBody AdjustReq r) {
        long aid = requests.requestAdjust(r.code(), r.delta(), r.reason() == null ? "수동 보정" : r.reason());
        return msg("재고 보정 승인 요청 #" + aid + "을 만들었어요.");
    }

    @PostMapping("/maintenance/{id}/done")
    public Map<String, String> maintenanceDone(@PathVariable long id) {
        return msg(maintenance.markDoneById(id));
    }

    // ---------------- 인테리어
    @PostMapping("/inquiries")
    public Map<String, String> createInquiry(@RequestBody InquiryService.NewInquiry r) {
        long id = inquiries.create(new InquiryService.NewInquiry(null, r.channel() == null ? "manual" : r.channel(),
                r.contactName(), r.contact(), r.company(), r.businessType(), r.region(), r.budget(), r.message()));
        return msg("문의 #" + id + " 등록 · 내일 10시 후속 연락 일정을 만들었어요");
    }

    public record StatusReq(String status, String note) {}

    @PostMapping("/inquiries/{id}/status")
    public Map<String, String> inquiryStatus(@PathVariable long id, @RequestBody StatusReq r) {
        return msg(inquiries.setStatus(id, r.status(), r.note()));
    }

    public record FollowupReq(LocalDate date, String time) {}

    @PostMapping("/inquiries/{id}/followup")
    public Map<String, String> followup(@PathVariable long id, @RequestBody FollowupReq r) {
        LocalTime t = r.time() == null || r.time().isBlank() ? LocalTime.of(10, 0) : LocalTime.parse(r.time());
        return msg(inquiries.setFollowup(id, r.date().atTime(t).atZone(props.zoneId()).toOffsetDateTime(), null));
    }

    // ---------------- 콘텐츠
    @PostMapping("/content/{id}/status")
    public Map<String, String> contentStatus(@PathVariable long id, @RequestBody StatusReq r) {
        return msg(content.setStatus(id, r.status()));
    }

    public record UrlReq(String url) {}

    @PostMapping("/content/{id}/published")
    public Map<String, String> published(@PathVariable long id, @RequestBody UrlReq r) {
        return msg(content.published(id, r.url()));
    }

    public record MemoReq(String memo, String kind) {}

    @PostMapping("/content/memo")
    public Map<String, String> memo(@RequestBody MemoReq r) {
        return msg("CASE_STUDY".equals(r.kind()) ? content.caseStudy(r.memo()) : content.tipReelFromMemo(r.memo()));
    }

    // ---------------- 공부
    public record LogReq(long subjectId, int minutes) {}

    @PostMapping("/study/log")
    public Map<String, String> log(@RequestBody LogReq r) {
        return msg(study.logById(r.subjectId(), r.minutes()));
    }

    public record WrongReq(long subjectId, String question, String note) {}

    @PostMapping("/study/wrong")
    public Map<String, String> wrong(@RequestBody WrongReq r) {
        return msg(study.addWrongById(r.subjectId(), r.question(), r.note()));
    }

    @PostMapping("/study/reviews/{id}/{action}")
    public Map<String, String> review(@PathVariable long id, @PathVariable String action) {
        return msg(switch (action) {
            case "done" -> study.reviewDone(id);
            case "snooze" -> study.reviewSnooze(id);
            case "skip" -> study.reviewSkip(id);
            default -> throw new com.mjos.core.BusinessException("알 수 없는 동작");
        });
    }
}
