package com.mjos.printing;

import com.fasterxml.jackson.databind.JsonNode;
import com.mjos.core.approval.ApprovalHandler;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.math.BigDecimal;

@Configuration
public class PrintingApprovalHandlers {

    public static final String ORDER_CANCEL = "ORDER_CANCEL";
    public static final String STOCK_ADJUST = "STOCK_ADJUST";

    @Bean
    ApprovalHandler orderCancelHandler(OrderService orders) {
        return new ApprovalHandler() {
            public String actionType() { return ORDER_CANCEL; }
            public String execute(JsonNode p) { return orders.cancel(p.path("orderId").asLong()); }
        };
    }

    @Bean
    ApprovalHandler stockAdjustHandler(InventoryService inventory) {
        return new ApprovalHandler() {
            public String actionType() { return STOCK_ADJUST; }
            public String execute(JsonNode p) {
                return inventory.adjust(p.path("code").asText(), new BigDecimal(p.path("delta").asText()), p.path("reason").asText());
            }
        };
    }
}
