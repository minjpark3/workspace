package com.mjos.telegram;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.mjos.content.ContentService;
import com.mjos.core.Json;
import com.mjos.interior.InquiryService;
import com.mjos.printing.CatalogService;
import com.mjos.printing.InventoryService;
import com.mjos.printing.OrderService;
import com.mjos.study.StudyService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 로컬 전용 웹 채팅 콘솔 (http://localhost:8080/dev). 운영 서버에서는 빈 자체가 만들어지지 않는다.
 */
@RestController
@RequestMapping("/dev")
@ConditionalOnProperty(name = "mjos.dev-console", havingValue = "true")
public class DevConsoleController {

    private final DevConsole dev;
    private final TelegramBot bot;
    private final Json json;
    private final CatalogService catalog;
    private final InventoryService inventory;
    private final OrderService orders;
    private final InquiryService inquiries;
    private final ContentService content;
    private final StudyService study;
    private final JdbcClient jdbc;

    public DevConsoleController(DevConsole dev, TelegramBot bot, Json json, CatalogService catalog,
                                InventoryService inventory, OrderService orders, InquiryService inquiries,
                                ContentService content, StudyService study, JdbcClient jdbc) {
        this.dev = dev;
        this.bot = bot;
        this.json = json;
        this.catalog = catalog;
        this.inventory = inventory;
        this.orders = orders;
        this.inquiries = inquiries;
        this.content = content;
        this.study = study;
        this.jdbc = jdbc;
    }

    @GetMapping(produces = MediaType.TEXT_HTML_VALUE)
    public String page() throws IOException {
        return new ClassPathResource("dev/console.html").getContentAsString(StandardCharsets.UTF_8);
    }

    @GetMapping("/messages")
    public DevConsole.Snapshot messages(@RequestParam(defaultValue = "0") long since) {
        return dev.since(since);
    }

    public record SendReq(String text) {}

    @PostMapping("/send")
    public Map<String, String> send(@RequestBody SendReq req) {
        dev.add(true, req.text(), null);
        ObjectNode u = json.object();
        ObjectNode m = u.putObject("message");
        m.putObject("chat").put("id", DevConsole.CHAT_ID);
        m.putObject("from").put("username", "dev");
        m.put("text", req.text());
        bot.handle(u);
        return Map.of("ok", "true");
    }

    public record PressReq(String data, String label, long messageId) {}

    @PostMapping("/press")
    public Map<String, String> press(@RequestBody PressReq req) {
        ObjectNode u = json.object();
        ObjectNode cq = u.putObject("callback_query");
        cq.put("id", "dev").put("data", req.data());
        cq.putObject("from").put("username", "dev");
        ObjectNode msg = cq.putObject("message");
        msg.putObject("chat").put("id", DevConsole.CHAT_ID);
        msg.put("message_id", req.messageId());
        bot.handle(u);
        return Map.of("ok", "true");
    }

    /** 화면 확인용 예시 데이터. 이미 상품이 있으면 아무것도 하지 않는다. */
    @PostMapping("/seed")
    public Map<String, String> seed() {
        if (!catalog.products().isEmpty()) return Map.of("result", "이미 데이터가 있어요");
        mat("PLA-BROWN", "FILAMENT", "PLA 갈색", "g", "22", "300");
        mat("PLA-WHITE", "FILAMENT", "PLA 흰색", "g", "22", "300");
        mat("PETG-BLACK", "FILAMENT", "PETG 검정", "g", "25", "300");
        mat("CLICKER-SW", "PART", "클리커 스위치", "ea", "350", "20");
        mat("KEYRING", "PART", "키링 고리", "ea", "120", "30");
        mat("MAGNET-6", "PART", "자석 6mm", "ea", "80", "40");
        mat("BOX-S", "PACKAGING", "포장 박스 S", "ea", "250", "20");
        catalog.upsertProduct(new CatalogService.ProductReq("FISH-CLICKER", "붕어빵 클리커", new BigDecimal("12000"), 40,
                new BigDecimal("200"), new BigDecimal("1.10"), List.of(
                bom("PLA-BROWN", "18"), bom("CLICKER-SW", "1"), bom("KEYRING", "1"), bom("BOX-S", "1"))));
        catalog.upsertProduct(new CatalogService.ProductReq("MINI-POT", "미니 자석 화분", new BigDecimal("15000"), 95,
                new BigDecimal("300"), new BigDecimal("1.15"), List.of(
                bom("PETG-BLACK", "45"), bom("MAGNET-6", "2"), bom("BOX-S", "1"))));
        inventory.receive("PLA-BROWN", new BigDecimal("600"), null);
        inventory.receive("PLA-WHITE", new BigDecimal("1000"), null);
        inventory.receive("PETG-BLACK", new BigDecimal("900"), null);
        inventory.receive("CLICKER-SW", new BigDecimal("25"), null);
        inventory.receive("KEYRING", new BigDecimal("50"), null);
        inventory.receive("MAGNET-6", new BigDecimal("60"), null);
        inventory.receive("BOX-S", new BigDecimal("30"), null);

        LocalDate today = LocalDate.now();
        orders.create(new OrderService.NewOrder("demo:1", "smartstore", "2026120100001", "김**", today.plusDays(3),
                new BigDecimal("3000"), null, List.of(new OrderService.NewItem("FISH-CLICKER", 10, null, "갈색", null)), null));
        orders.create(new OrderService.NewOrder("demo:2", "idus", "ID-7781", "이**", today.plusDays(6),
                new BigDecimal("3500"), null, List.of(new OrderService.NewItem("MINI-POT", 4, null, null, null)), null));

        inquiries.create(new InquiryService.NewInquiry("demo:inq1", "form", "박사장", "010-1234-5678", "브루잉카페",
                "카페", "성수동", "4천만원", "20평 상가 카페 인테리어 견적 문의드립니다. 전기 승압이 필요한지 궁금해요."));
        content.createIdea("MOLDMOLT", "REEL", "붕어빵 클리커 출력 타임랩스");
        content.createIdea("YOUTUBE", "LONGFORM", "3D 프린터 3대로 부업 시작한 한 달 기록");

        study.upsertSubject("정보처리기사", null, null, 60);
        study.addUnits(study.subject("정보처리기사").id(), List.of("소프트웨어 설계", "소프트웨어 개발", "데이터베이스 구축", "프로그래밍 언어 활용", "정보시스템 구축 관리"));
        study.upsertSubject("정보보안기사", null, null, 60);
        study.addWrong("정보처리", "정규화 과정에서 이행적 함수 종속을 제거하는 단계는?", "제3정규형(3NF)");
        study.addWrong("정보처리", "UML 다이어그램 중 정적 다이어그램이 아닌 것은? (클래스/객체/시퀀스/컴포넌트)", "시퀀스 다이어그램 — 동적(행위) 다이어그램");
        study.addWrong("정보보안", "대칭키 암호가 아닌 것은? (AES/SEED/RSA/ARIA)", "RSA — 공개키(비대칭) 암호");
        jdbc.sql("update review_items set due_date = current_date").update();
        return Map.of("result", "예시 데이터를 넣었어요");
    }

    private void mat(String code, String kind, String name, String unit, String cost, String safety) {
        catalog.upsertMaterial(new CatalogService.MaterialReq(code, kind, name, null, null, unit, new BigDecimal(cost), new BigDecimal(safety)));
    }

    private static CatalogService.BomReq bom(String code, String qty) {
        return new CatalogService.BomReq(code, new BigDecimal(qty));
    }
}
