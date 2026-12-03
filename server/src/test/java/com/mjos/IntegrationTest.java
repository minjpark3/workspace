package com.mjos;

import com.mjos.core.Domain;
import com.mjos.core.approval.ApprovalService;
import com.mjos.interior.InquiryService;
import com.mjos.printing.*;
import com.mjos.report.DashboardService;
import com.mjos.study.StudyService;
import com.mjos.telegram.TelegramBot;
import io.zonky.test.db.AutoConfigureEmbeddedDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureEmbeddedDatabase(provider = AutoConfigureEmbeddedDatabase.DatabaseProvider.ZONKY,
        refresh = AutoConfigureEmbeddedDatabase.RefreshMode.AFTER_EACH_TEST_METHOD)
class IntegrationTest {

    @Autowired CatalogService catalog;
    @Autowired InventoryService inventory;
    @Autowired OrderService orders;
    @Autowired PrinterService printers;
    @Autowired ApprovalService approvals;
    @Autowired InquiryService inquiries;
    @Autowired StudyService study;
    @Autowired DashboardService dashboard;
    @Autowired TelegramBot bot;
    @Autowired JdbcClient jdbc;
    @Autowired com.mjos.report.BoardService board;
    @Autowired com.mjos.ai.IntentService intent;
    @Autowired com.mjos.core.Json json;

    @BeforeEach
    void seed() {
        printers.syncFromConfig();
        catalog.upsertMaterial(new CatalogService.MaterialReq("PLA-BROWN", "FILAMENT", "PLA 갈색", "PLA", "갈색", "g", new BigDecimal("25"), new BigDecimal("200")));
        catalog.upsertMaterial(new CatalogService.MaterialReq("PLA-WHITE", "FILAMENT", "PLA 흰색", "PLA", "흰색", "g", new BigDecimal("25"), new BigDecimal("200")));
        catalog.upsertMaterial(new CatalogService.MaterialReq("CLICKER-SW", "PART", "클리커 스위치", null, null, "ea", new BigDecimal("400"), new BigDecimal("10")));
        catalog.upsertProduct(new CatalogService.ProductReq("FISH-CLICKER", "붕어빵 클리커", new BigDecimal("12000"), 40,
                new BigDecimal("300"), new BigDecimal("1.10"),
                List.of(new CatalogService.BomReq("PLA-BROWN", new BigDecimal("20")),
                        new CatalogService.BomReq("CLICKER-SW", new BigDecimal("1")))));
        inventory.receive("PLA-BROWN", new BigDecimal("1000"), null);
        inventory.receive("CLICKER-SW", new BigDecimal("30"), null);
    }

    private OrderService.Created order(String key, int qty, String filament) {
        return orders.create(new OrderService.NewOrder(key, "smartstore", "SS-1", "홍길동", LocalDate.now().plusDays(5),
                new BigDecimal("3000"), null, List.of(new OrderService.NewItem("FISH-CLICKER", qty, null, null, filament)), null));
    }

    @Test
    void orderReservesThenConsumesStock() {
        var created = order("smartstore:1", 10, null);
        var brown = inventory.byCode("PLA-BROWN");
        assertThat(brown.onHand()).isEqualByComparingTo("1000");
        assertThat(brown.reserved()).isEqualByComparingTo("220");    // 20g × 10 × 1.1
        assertThat(brown.available()).isEqualByComparingTo("780");
        assertThat(inventory.byCode("CLICKER-SW").reserved()).isEqualByComparingTo("10");

        orders.markPrinted(created.orderId());
        brown = inventory.byCode("PLA-BROWN");
        assertThat(brown.onHand()).isEqualByComparingTo("780");
        assertThat(brown.reserved()).isEqualByComparingTo("0");

        // 발송 시 이미 차감된 재고는 다시 차감되지 않는다
        orders.ship(created.orderId());
        assertThat(inventory.byCode("PLA-BROWN").onHand()).isEqualByComparingTo("780");
    }

    @Test
    void filamentColorOverrideReservesChosenColor() {
        order(null, 5, "PLA-WHITE");
        assertThat(inventory.byCode("PLA-WHITE").reserved()).isEqualByComparingTo("110");
        assertThat(inventory.byCode("PLA-BROWN").reserved()).isEqualByComparingTo("0");
        assertThat(inventory.byCode("PLA-WHITE").belowSafety()).isTrue(); // 재고 0
    }

    @Test
    void duplicateIngestIsIgnored() {
        var first = order("smartstore:dup", 1, null);
        var second = order("smartstore:dup", 1, null);
        assertThat(second.duplicate()).isTrue();
        assertThat(second.orderId()).isEqualTo(first.orderId());
        assertThat(jdbc.sql("select count(*) from orders").query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void cancelGoesThroughApprovalAndExecutesOnce() {
        var created = order(null, 2, null);
        long aid = approvals.request(Domain.PRINTING, PrintingApprovalHandlers.ORDER_CANCEL, "취소", Map.of("orderId", created.orderId()), Duration.ofDays(1));
        assertThat(orders.get(created.orderId()).status()).isEqualTo("RECEIVED");

        String r1 = approvals.decide(aid, ApprovalService.Decision.APPROVE);
        String r2 = approvals.decide(aid, ApprovalService.Decision.APPROVE); // 버튼 두 번 클릭
        assertThat(r1).contains("실행 완료");
        assertThat(r2).contains("이미 처리됨");
        assertThat(orders.get(created.orderId()).status()).isEqualTo("CANCELLED");
        assertThat(inventory.byCode("PLA-BROWN").reserved()).isEqualByComparingTo("0");
    }

    @Test
    void stockAdjustWaitsForApproval() {
        long brown = catalog.material("PLA-BROWN").id();
        assertThat(bot.click(1L, "s:ar:" + brown + ":-50:0").text()).contains("승인 요청");
        assertThat(inventory.byCode("PLA-BROWN").onHand()).isEqualByComparingTo("1000");
        long aid = approvals.open().get(0).id();
        approvals.decide(aid, ApprovalService.Decision.APPROVE);
        assertThat(inventory.byCode("PLA-BROWN").onHand()).isEqualByComparingTo("950");
    }

    @Test
    void inquiryIngestCreatesFollowupTask() {
        long id = inquiries.create(new InquiryService.NewInquiry("talk:1", "talktalk", "김사장", "010-0000-0000", "카페A", "카페", "성수", "5천", "견적 문의"));
        long dup = inquiries.create(new InquiryService.NewInquiry("talk:1", "talktalk", "김사장", null, null, null, null, null, null));
        assertThat(id).isPositive();
        assertThat(dup).isEqualTo(-1);
        assertThat(jdbc.sql("select count(*) from tasks_schedules where ref_type='INQUIRY'").query(Long.class).single()).isEqualTo(1);
        assertThat(bot.click(1L, "l:st:" + id + ":2").text()).contains("상담 중");
    }

    @Test
    void studyReviewCycleRespectsCap() {
        study.upsertSubject("정보처리기사", LocalDate.now().plusDays(60), null, 90);
        for (int i = 0; i < 8; i++) study.addWrong("정보처리", "문제 " + i, "해설 " + i);
        jdbc.sql("update review_items set due_date = current_date").update();
        var today = study.todayReviews();
        assertThat(today).hasSize(5); // 상한
        assertThat(study.reviewDone(today.get(0).id())).contains("다음 복습");
        assertThat(study.reviewSnooze(today.get(1).id())).contains("내일");
        assertThat(study.todayReviews()).hasSize(5); // 남은 6개 중 상한 5
    }

    @Test
    void telegramCommandsAndReportsRender() {
        order(null, 3, null);
        study.upsertSubject("정보보안기사", null, null, 60);
        for (String cmd : List.of("/menu", "/help", "/today", "/printer", "/order", "/stock",
                "/profit", "/maintenance", "/content", "/lead", "/study", "/wrong", "/approvals", "/ai")) {
            String reply = bot.reply(1L, cmd);
            assertThat(reply).as(cmd).isNotBlank().doesNotContain("🚨");
        }
        assertThat(bot.reply(1L, "/order new")).contains("어떤 상품");   // 명령어는 버튼 흐름의 바로가기
        assertThat(bot.reply(1L, "/nope")).contains("모르는 명령");
        assertThat(bot.reply(1L, "/memo 상가 배수 구배 문제 해결")).contains("아이디어로 저장"); // AI 키 없음
        assertThat(dashboard.snapshotJson()).contains("붕어빵 클리커");
        assertThat(dashboard.morningReport()).contains("오늘의 MJ OS 현황");
        var b = board.build();
        assertThat(b.sales30()).hasSize(30);
        assertThat(b.kpi().activeOrders()).isEqualTo(1);
        assertThat(b.inquiryFunnel()).containsKeys("NEW", "WON");
    }

    @Test
    void telegramButtonFlows() {
        long chat = 7L;
        // 하단 메뉴로 주문 등록: 상품 → 수량 → 색상 → 납기 → 채널 → 확인
        var start = bot.reply(chat, "➕ 주문 등록");
        assertThat(start).contains("어떤 상품");
        long pid = catalog.productBySku("FISH-CLICKER").id();
        assertThat(bot.click(chat, "ow:p:" + pid).text()).contains("몇 개");
        assertThat(bot.click(chat, "ow:q:5").text()).contains("색상");
        long white = catalog.material("PLA-WHITE").id();
        assertThat(bot.click(chat, "ow:c:" + white).text()).contains("납기");
        assertThat(bot.click(chat, "ow:d:3").text()).contains("채널");
        var confirm = bot.click(chat, "ow:h:smartstore");
        assertThat(confirm.text()).contains("이대로 등록").contains("PLA 흰색");
        assertThat(bot.click(chat, "ow:ok").text()).contains("주문 #");
        assertThat(inventory.byCode("PLA-WHITE").reserved()).isEqualByComparingTo("110");

        // 주문 목록 → 상세 → 출력 완료 (같은 메시지 수정)
        long orderId = orders.activeOrders().get(0).id();
        var detail = bot.click(chat, "o:v:" + orderId);
        assertThat(detail.edit()).isTrue();
        assertThat(bot.click(chat, "o:p:" + orderId).text()).contains("출력 완료");

        // 직접 입력 수량
        bot.reply(chat, "➕ 주문 등록");
        bot.click(chat, "ow:p:" + pid);
        bot.click(chat, "ow:qi");
        assertThat(bot.reply(chat, "12")).contains("색상");

        // 문의 등록: 글 → 글 → 버튼 → 글 → 버튼
        bot.reply(chat, "🏢 문의");
        bot.click(chat, "l:n");
        assertThat(bot.reply(chat, "성수 카페B")).contains("연락처");
        assertThat(bot.reply(chat, "010-1111-2222")).contains("업종");
        assertThat(bot.click(chat, "l:bt:0").text()).contains("지역");
        assertThat(bot.reply(chat, "성수동")).contains("예산");
        assertThat(bot.click(chat, "l:bg:2").text()).contains("등록");
        long leadId = inquiries.open().get(0).id();
        assertThat(bot.click(chat, "l:st:" + leadId + ":2").text()).contains("상담 중");

        // 입고 버튼
        long sw = catalog.material("CLICKER-SW").id();
        assertThat(bot.click(chat, "s:rq:" + sw + ":20").text()).contains("입고 20");

        // 공부: 기록, 오답 등록
        study.upsertSubject("정보처리기사", null, null, 60);
        long sid = study.subject("정보처리").id();
        assertThat(bot.click(chat, "st:lm:" + sid + ":45").text()).contains("45분 기록");
        bot.click(chat, "st:ws:" + sid);
        assertThat(bot.reply(chat, "3NF 정의는?")).contains("정답");
        assertThat(bot.reply(chat, "이행적 종속 제거")).contains("오답");

        // 메뉴 화면들이 오류 없이 열린다
        for (String k : List.of("📋 오늘", "🧾 주문", "📦 재고", "🖨 프린터", "🏢 문의", "🎬 콘텐츠", "📚 공부", "/menu")) {
            assertThat(bot.reply(chat, k)).as(k).isNotBlank().doesNotContain("🚨").doesNotStartWith("⚠️");
        }
        for (String d : List.of("t", "p:m", "s:r", "s:a", "c:l", "st:t", "st:l", "st:w", "l:l", "o:l")) {
            assertThat(bot.click(chat, d).text()).as(d).isNotBlank().doesNotContain("🚨");
        }
    }

    private com.mjos.ai.IntentService.ToolCall call(String name, String inputJson) {
        return new com.mjos.ai.IntentService.ToolCall(name, json.read(inputJson));
    }

    @Test
    void naturalLanguagePlanNeedsConfirmationAndRunsOnce() {
        // AI가 "스마트스토어 붕어빵 흰색 10개 12/20까지, PLA 갈색 1kg 입고" 를 이렇게 정리했다고 가정
        var plan = intent.plan("붕어빵 흰색 10개, 갈색 1kg 들어옴", List.of(
                call("create_order", "{\"sku\":\"FISH-CLICKER\",\"quantity\":10,\"filament_code\":\"PLA-WHITE\",\"due_date\":\"2026-12-20\",\"channel\":\"smartstore\"}"),
                call("receive_stock", "{\"material_code\":\"PLA-BROWN\",\"quantity\":1000}")));
        assertThat(plan.executable()).isTrue();
        String confirm = com.mjos.ai.IntentService.confirmText(plan);
        assertThat(confirm).contains("붕어빵 클리커 × 10").contains("PLA 흰색").contains("스마트스토어").contains("PLA 갈색 +1,000g");

        // 확인 전에는 아무것도 바뀌지 않는다
        assertThat(orders.activeOrders()).isEmpty();
        assertThat(inventory.byCode("PLA-BROWN").onHand()).isEqualByComparingTo("1000");

        // 텔레그램 [✅ 실행] 버튼
        var done = bot.click(9L, "nl:ok:" + plan.id());
        assertThat(done.text()).contains("처리했어요").contains("주문 #");
        assertThat(orders.activeOrders()).hasSize(1);
        assertThat(inventory.byCode("PLA-BROWN").onHand()).isEqualByComparingTo("2000");

        // 같은 버튼을 다시 눌러도 두 번 실행되지 않는다
        assertThat(bot.click(9L, "nl:ok:" + plan.id()).text()).contains("만료됐거나 이미 실행");
        assertThat(orders.activeOrders()).hasSize(1);
    }

    @Test
    void naturalLanguageRejectsUnknownCodesAndRoutesRiskyActionsToApproval() {
        var bad = intent.plan("없는 상품 주문", List.of(call("create_order", "{\"sku\":\"NOPE\",\"quantity\":1}")));
        assertThat(bad.executable()).isFalse();
        assertThat(com.mjos.ai.IntentService.confirmText(bad)).contains("상품 SKU 없음");
        assertThatThrownBy(() -> intent.execute(bad.id())).hasMessageContaining("실행하지 않았어요");

        var created = order(null, 2, null);
        var risky = intent.plan("2번 주문 취소해줘", List.of(call("cancel_order", "{\"order_id\":" + created.orderId() + "}")));
        intent.execute(risky.id());
        // 바로 취소되지 않고 승인 대기로 간다
        assertThat(orders.get(created.orderId()).status()).isEqualTo("RECEIVED");
        assertThat(approvals.open()).hasSize(1);

        // 취소 버튼
        var p2 = intent.plan("x", List.of(call("receive_stock", "{\"material_code\":\"PLA-BROWN\",\"quantity\":10}")));
        assertThat(bot.click(9L, "nl:no:" + p2.id()).text()).contains("취소했어요");
        assertThatThrownBy(() -> intent.execute(p2.id())).hasMessageContaining("만료");
    }

    @Test
    void freeTextWithoutAiKeyExplainsHowToEnable() {
        assertThat(bot.reply(9L, "붕어빵 10개 주문 들어왔어")).contains("ANTHROPIC_API_KEY");
    }

    @Test
    void oneShotButtonsReplaceTheirOwnMessage() {
        // 승인 버튼: 같은 메시지를 결과로 바꾸고 버튼을 없앤다
        var created = order(null, 1, null);
        bot.click(3L, "o:x:" + created.orderId());
        long aid = approvals.open().get(0).id();
        var r = bot.click(3L, "ap:" + aid + ":A");
        assertThat(r.edit()).isTrue();
        assertThat(r.buttons()).isEmpty();
        assertThat(r.text()).contains("주문 취소").contains("실행 완료");

        // 복습 카드: 정답 보기 → 같은 카드에 정답 표시, 완료 → 결과로 교체
        study.upsertSubject("정보처리기사", null, null, 60);
        study.addWrong("정보처리", "3NF 는?", "이행적 종속 제거");
        jdbc.sql("update review_items set due_date = current_date").update();
        long rid = study.todayReviews().get(0).id();
        assertThat(bot.click(3L, "rn:" + rid).text()).contains("이행적 종속 제거");
        var done = bot.click(3L, "rv:" + rid + ":D");
        assertThat(done.edit()).isTrue();
        assertThat(done.text()).contains("다음 복습");
        assertThat(bot.click(3L, "rv:" + rid + ":D").text()).contains("이미 처리된");
    }
}
