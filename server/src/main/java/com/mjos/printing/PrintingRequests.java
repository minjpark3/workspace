package com.mjos.printing;

import com.mjos.core.Domain;
import com.mjos.core.Fmt;
import com.mjos.core.approval.ApprovalService;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Map;

/** 승인이 필요한 3D 작업 요청 (텔레그램·대시보드 공용). */
@Component
public class PrintingRequests {

    private final ApprovalService approvals;
    private final OrderService orders;
    private final InventoryService inventory;

    public PrintingRequests(ApprovalService approvals, OrderService orders, InventoryService inventory) {
        this.approvals = approvals;
        this.orders = orders;
        this.inventory = inventory;
    }

    public long requestCancel(long orderId) {
        var o = orders.get(orderId);
        return approvals.request(Domain.PRINTING, PrintingApprovalHandlers.ORDER_CANCEL,
                "주문 #" + orderId + " 취소\n" + o.itemsText() + "\n매출 " + Fmt.won(o.salesAmount())
                        + "\n→ 예약 재고 해제, 캘린더 일정 삭제",
                Map.of("orderId", orderId), Duration.ofDays(3));
    }

    public long requestAdjust(String code, BigDecimal delta, String reason) {
        var s = inventory.byCode(code);
        return approvals.request(Domain.PRINTING, PrintingApprovalHandlers.STOCK_ADJUST,
                "재고 수동 보정: " + s.name() + " " + (delta.signum() > 0 ? "+" : "") + Fmt.qty(delta) + s.unit()
                        + "\n사유: " + reason + "\n현재고 " + Fmt.qty(s.onHand()) + " → " + Fmt.qty(s.onHand().add(delta)) + s.unit(),
                Map.of("code", s.code(), "delta", delta.toPlainString(), "reason", reason), Duration.ofDays(3));
    }
}
