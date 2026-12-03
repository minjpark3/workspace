package com.mjos.telegram;

import com.mjos.ai.AiClient;
import com.mjos.ai.IntentService;
import com.mjos.config.MjosProperties;
import com.mjos.content.ContentService;
import com.mjos.core.BusinessException;
import com.mjos.core.Fmt;
import com.mjos.core.Notifier.Button;
import com.mjos.core.approval.ApprovalService;
import com.mjos.interior.InquiryService;
import com.mjos.printing.*;
import com.mjos.report.DashboardService;
import com.mjos.study.StudyService;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 버튼만으로 쓰는 텔레그램 화면들.
 *  - 하단 고정 메뉴(오늘/주문 등록/주문/재고/프린터/문의/콘텐츠/공부)
 *  - 목록 → 상세 → 동작 버튼, 화면 이동은 같은 메시지를 수정(edit)해서 대화창이 쌓이지 않게
 *  - 주문·문의 등록, 입고·보정, 공부 기록·오답 등록은 단계별 버튼 + 꼭 필요한 곳만 글 입력
 * callback_data 는 64바이트 제한이 있어 짧은 코드(o:v:12 등)를 쓴다.
 */
@Component
public class TelegramFlows {

    /** edit=true 면 버튼을 누른 그 메시지를 바꾸고, keyboard=true 면 하단 고정 메뉴를 함께 보낸다. */
    public record Reply(String text, List<List<Button>> buttons, boolean edit, boolean keyboard) {
        static Reply send(String text, List<List<Button>> b) { return new Reply(text, b, false, false); }
        static Reply edit(String text, List<List<Button>> b) { return new Reply(text, b, true, false); }
        static Reply of(boolean edit, String text, List<List<Button>> b) { return new Reply(text, b, edit, false); }
    }

    static final String K_TODAY = "📋 오늘", K_NEW_ORDER = "➕ 주문 등록", K_ORDERS = "🧾 주문", K_STOCK = "📦 재고",
            K_PRINTER = "🖨 프린터", K_LEADS = "🏢 문의", K_CONTENT = "🎬 콘텐츠", K_STUDY = "📚 공부";
    static final List<List<String>> KEYBOARD = List.of(
            List.of(K_TODAY, K_NEW_ORDER),
            List.of(K_ORDERS, K_STOCK, K_PRINTER),
            List.of(K_LEADS, K_CONTENT, K_STUDY));

    private static final List<String> BUSINESS = List.of("카페", "음식점", "주점", "미용·네일", "병원·약국", "사무실", "매장·쇼룸", "기타");
    private static final List<String> BUDGET = List.of("3천만 미만", "3~5천만", "5천만~1억", "1억 이상", "미정");
    private static final List<String> ADJUST_REASONS = List.of("출력 실패", "파손·불량", "실사 보정", "기타");
    private static final List<String> CONTENT_MOVES = List.of("IDEA", "EDITING", "ON_HOLD", "DROPPED");
    private static final Map<String, String> CHANNELS = new LinkedHashMap<>();
    static {
        CHANNELS.put("smartstore", "스마트스토어");
        CHANNELS.put("coupang", "쿠팡");
        CHANNELS.put("idus", "아이디어스");
        CHANNELS.put("direct", "직접 판매");
    }

    private record Pending(String kind, Map<String, String> data) {}

    private static final class OrderDraft {
        Long productId;
        Integer qty;
        Long materialId;
        LocalDate due;
        String channel;
    }

    private static final class LeadDraft {
        String company, contact, businessType, region;
    }

    private final Map<Long, Pending> pending = new ConcurrentHashMap<>();
    private final Map<Long, OrderDraft> orderDrafts = new ConcurrentHashMap<>();
    private final Map<Long, LeadDraft> leadDrafts = new ConcurrentHashMap<>();

    private final TelegramApi api;
    private final MjosProperties props;
    private final CatalogService catalog;
    private final InventoryService inventory;
    private final OrderService orders;
    private final PrintingRequests requests;
    private final PrinterService printers;
    private final MaintenanceService maintenance;
    private final InquiryService inquiries;
    private final ContentService content;
    private final StudyService study;
    private final DashboardService dashboard;
    private final ApprovalService approvals;
    private final IntentService intent;
    private final ProfitService profit;
    private final AiClient ai;

    public TelegramFlows(TelegramApi api, MjosProperties props, CatalogService catalog, InventoryService inventory,
                         OrderService orders, PrintingRequests requests, PrinterService printers,
                         MaintenanceService maintenance, InquiryService inquiries, ContentService content,
                         StudyService study, DashboardService dashboard, @Lazy ApprovalService approvals,
                         IntentService intent, ProfitService profit, AiClient ai) {
        this.intent = intent;
        this.profit = profit;
        this.ai = ai;
        this.api = api;
        this.props = props;
        this.catalog = catalog;
        this.inventory = inventory;
        this.orders = orders;
        this.requests = requests;
        this.printers = printers;
        this.maintenance = maintenance;
        this.inquiries = inquiries;
        this.content = content;
        this.study = study;
        this.dashboard = dashboard;
        this.approvals = approvals;
    }

    // =================================================================== 진입점

    /** 처리하지 않는 글이면 null (→ 기존 /명령어 또는 AI 비서로 넘어감) */
    public Reply onText(long chatId, String text) {
        switch (text) {
            case "/start", "/menu" -> {
                clear(chatId);
                return new Reply("MJ OS 입니다 👋\n아래 메뉴 버튼으로 대부분의 일을 할 수 있어요.\n(명령어 목록: /help)", List.of(), false, true);
            }
            case K_TODAY -> { clear(chatId); return today(false); }
            case K_NEW_ORDER -> { clear(chatId); return orderStart(chatId, false); }
            case K_ORDERS -> { clear(chatId); return orderList(false); }
            case K_STOCK -> { clear(chatId); return stockHome(false, null); }
            case K_PRINTER -> { clear(chatId); return printerHome(false); }
            case K_LEADS -> { clear(chatId); return leadList(false); }
            case K_CONTENT -> { clear(chatId); return contentList(false); }
            case K_STUDY -> { clear(chatId); return studyHome(false); }
            default -> { }
        }
        if (text.startsWith("/")) { clear(chatId); return command(chatId, text); }
        Pending p = pending.remove(chatId);
        if (p != null) return onPendingText(chatId, p, text.trim());
        return natural(text);
    }

    /** 처리하지 않는 버튼이면 null (→ 기존 승인·복습 버튼 처리로 넘어감) */
    public Reply onCallback(long chatId, String data) {
        String[] a = data.split(":");
        return switch (a[0]) {
            case "t" -> today(true);
            case "a" -> approvalsList(chatId);
            case "o" -> orderCb(a);
            case "ow" -> orderWizard(chatId, a);
            case "s" -> stockCb(chatId, a);
            case "p" -> printerCb(a);
            case "l" -> leadCb(chatId, a);
            case "c" -> contentCb(chatId, a);
            case "st" -> studyCb(chatId, a);
            case "x" -> { clear(chatId); yield Reply.edit("취소했어요.", List.of()); }
            case "nl" -> naturalCb(a);
            case "ap" -> approvalCb(chatId, a);
            case "rv" -> reviewCb(a);
            case "rn" -> reviewCard(study.pendingReview(Long.parseLong(a[1])), true, true);
            case "op" -> Reply.edit(orders.markPrinted(Long.parseLong(a[1])), rows(List.of(b("🧾 주문 목록", "o:l"))));
            default -> null;
        };
    }

    public void expectRevision(long chatId, long approvalId) {
        pending.put(chatId, new Pending("REVISION", Map.of("id", String.valueOf(approvalId))));
    }

    private void clear(long chatId) {
        pending.remove(chatId);
        orderDrafts.remove(chatId);
        leadDrafts.remove(chatId);
    }

    private static Button b(String text, String data) {
        return new Button(text, data);
    }

    @SafeVarargs
    private static List<List<Button>> rows(List<Button>... r) {
        List<List<Button>> out = new ArrayList<>();
        for (var row : r) if (!row.isEmpty()) out.add(row);
        return out;
    }

    /** 버튼 목록을 n개씩 줄로 */
    private static List<List<Button>> grid(List<Button> buttons, int perRow) {
        List<List<Button>> out = new ArrayList<>();
        for (int i = 0; i < buttons.size(); i += perRow) out.add(new ArrayList<>(buttons.subList(i, Math.min(i + perRow, buttons.size()))));
        return out;
    }

    private static String cut(String s, int n) {
        if (s == null) return "";
        return s.length() > n ? s.substring(0, n) + "…" : s;
    }

    private static int parseInt(String s) {
        try {
            return Integer.parseInt(s.replaceAll("[^0-9-]", ""));
        } catch (NumberFormatException e) {
            throw new BusinessException("숫자로 보내주세요 (예: 12)");
        }
    }

    // =================================================================== 자연어 (AI가 정리 → 버튼으로 확인 후 실행)

    private Reply natural(String text) {
        var r = intent.understand(text);
        if (r.answer() != null) return Reply.send(r.answer(), List.of());
        var plan = r.plan();
        List<List<Button>> bs = plan.executable()
                ? rows(List.of(b("✅ 실행", "nl:ok:" + plan.id()), b("✕ 취소", "nl:no:" + plan.id())))
                : rows(List.of(b("닫기", "nl:no:" + plan.id())));
        return Reply.send(IntentService.confirmText(plan), bs);
    }

    private Reply naturalCb(String[] a) {
        if ("no".equals(a[1])) {
            intent.discard(a[2]);
            return Reply.edit("취소했어요. 다시 말하거나 아래 메뉴를 써주세요.", List.of());
        }
        String summary = IntentService.confirmText(intent.get(a[2]));
        List<String> results = intent.execute(a[2]);
        return Reply.edit(summary.replaceFirst("^이렇게 (.*)처리할까요\\?", "✔ 처리했어요") + "\n\n" + String.join("\n\n", results),
                rows(List.of(b("📋 오늘", "t"))));
    }

    // =================================================================== 오늘

    Reply today(boolean edit) {
        long ap = approvals.countOpen(null);
        long follow = inquiries.followupsDueBy(LocalDate.now(props.zoneId()).plusDays(1).atStartOfDay(props.zoneId()).toOffsetDateTime()).size();
        long reviews = Math.min(study.backlog(), props.study().dailyReviewCap());
        List<List<Button>> r = new ArrayList<>();
        if (ap > 0) r.add(List.of(b("🟡 승인 대기 " + ap + "건 처리하기", "a:l")));
        r.add(List.of(b("🧾 주문", "o:l"), b("📦 재고", "s:l"), b("🖨 프린터", "p:l")));
        r.add(List.of(b("📞 오늘 연락 " + follow, "l:l"), b("🔁 복습 " + reviews, "st:t")));
        r.add(List.of(b("🔄 새로고침", "t")));
        return Reply.of(edit, dashboard.morningReport(), r);
    }

    private Reply approvalsList(long chatId) {
        var list = approvals.open();
        if (list.isEmpty()) return Reply.edit("🟢 승인 대기 없음", rows(List.of(b("← 오늘", "t"))));
        for (var a : list) {
            api.sendMessage(chatId, "🟡 #" + a.id() + " " + ApprovalService.label(a.actionType()) + "\n\n" + cut(a.summary(), 1500),
                    ApprovalService.buttons(a.id()));
        }
        return Reply.edit("승인 대기 " + list.size() + "건을 아래에 보냈어요 ↓", rows(List.of(b("← 오늘", "t"))));
    }

    // =================================================================== 주문

    private Reply orderCb(String[] a) {
        return switch (a[1]) {
            case "l" -> orderList(true);
            case "v" -> orderDetail(Long.parseLong(a[2]), null);
            case "p" -> orderDetail(Long.parseLong(a[2]), orders.markPrinted(Long.parseLong(a[2])));
            case "s" -> orderDetail(Long.parseLong(a[2]), orders.ship(Long.parseLong(a[2])));
            case "x" -> {
                long aid = requests.requestCancel(Long.parseLong(a[2]));
                yield Reply.edit("취소 승인 요청 #" + aid + "을 보냈어요 ↓ 승인하면 취소됩니다.", rows(List.of(b("← 주문 목록", "o:l"))));
            }
            default -> null;
        };
    }

    Reply orderList(boolean edit) {
        var list = orders.activeOrders();
        List<Button> items = new ArrayList<>();
        StringBuilder sb = new StringBuilder("🧾 진행 주문 " + list.size() + "건 · 대기열 " + String.format("%.1f", orders.queueHours()) + "시간\n");
        for (var o : list) {
            boolean late = o.dueDate() != null && o.estimatedShipDate().isAfter(o.dueDate());
            sb.append("\n#").append(o.id()).append(" ").append("RECEIVED".equals(o.status()) ? "접수" : "출력완료")
                    .append(" · ").append(cut(o.itemsText(), 40))
                    .append(o.dueDate() != null ? " · 납기 " + o.dueDate().toString().substring(5) : "")
                    .append(late ? " ⚠️" : "");
            items.add(b("#" + o.id() + " " + cut(o.itemsText(), 18), "o:v:" + o.id()));
        }
        if (list.isEmpty()) sb.append("\n진행 중인 주문이 없어요.");
        else sb.append("\n\n눌러서 출력 완료·발송·취소");
        List<List<Button>> r = grid(items, 2);
        r.add(List.of(b("➕ 주문 등록", "ow:s"), b("🔄 새로고침", "o:l")));
        return Reply.of(edit, sb.toString(), r);
    }

    private Reply orderDetail(long id, String result) {
        var o = orders.get(id);
        boolean late = o.dueDate() != null && o.estimatedShipDate().isAfter(o.dueDate());
        String status = switch (o.status()) {
            case "RECEIVED" -> "접수 (출력 대기)";
            case "PRINTED" -> "출력 완료 (발송 대기)";
            case "SHIPPED" -> "발송 완료";
            case "CANCELLED" -> "취소됨";
            default -> o.status();
        };
        String text = (result == null ? "" : result + "\n\n")
                + "🧾 주문 #" + o.id() + "\n" + o.itemsText()
                + "\n\n상태: " + status
                + "\n채널: " + CHANNELS.getOrDefault(o.channel(), o.channel()) + (o.customerName() != null ? " · " + o.customerName() : "")
                + "\n매출: " + Fmt.won(o.salesAmount()) + " · 출력 " + Fmt.minutes(o.printMinutes())
                + "\n납기: " + (o.dueDate() == null ? "없음" : o.dueDate()) + " · 예상 출고: " + o.estimatedShipDate()
                + (late ? "\n⚠️ 납기보다 늦을 수 있어요" : "");
        List<Button> acts = new ArrayList<>();
        if ("RECEIVED".equals(o.status())) acts.add(b("✅ 출력 완료", "o:p:" + id));
        if ("RECEIVED".equals(o.status()) || "PRINTED".equals(o.status())) acts.add(b("🚚 발송 완료", "o:s:" + id));
        List<Button> danger = new ArrayList<>();
        if ("RECEIVED".equals(o.status()) || "PRINTED".equals(o.status())) danger.add(b("🗑 취소 요청", "o:x:" + id));
        return Reply.edit(text, rows(acts, danger, List.of(b("← 주문 목록", "o:l"))));
    }

    // ---- 주문 등록 마법사

    private Reply orderStart(long chatId, boolean edit) {
        orderDrafts.put(chatId, new OrderDraft());
        var products = catalog.productOptions();
        if (products.isEmpty()) return Reply.of(edit, "등록된 상품이 없어요.\n대시보드(/board) > 등록 탭에서 상품을 먼저 추가해 주세요.", List.of());
        List<Button> bs = products.stream().map(p -> b(p.name() + " · " + Fmt.won(p.price()), "ow:p:" + p.id())).toList();
        List<List<Button>> r = grid(bs, 1);
        r.add(List.of(b("✕ 취소", "x")));
        return Reply.of(edit, "➕ 주문 등록 1/5\n어떤 상품인가요?", r);
    }

    private OrderDraft draft(long chatId) {
        OrderDraft d = orderDrafts.get(chatId);
        if (d == null) throw new BusinessException("주문 등록이 만료됐어요. '➕ 주문 등록'을 다시 눌러주세요.");
        return d;
    }

    private Reply orderWizard(long chatId, String[] a) {
        switch (a[1]) {
            case "s" -> { return orderStart(chatId, true); }
            case "p" -> { draft(chatId).productId = Long.parseLong(a[2]); return orderQty(chatId, true); }
            case "q" -> { draft(chatId).qty = Integer.parseInt(a[2]); return afterQty(chatId, true); }
            case "qi" -> {
                draft(chatId);
                pending.put(chatId, new Pending("ORDER_QTY", Map.of()));
                return Reply.edit("수량을 숫자로 보내주세요.", rows(List.of(b("✕ 취소", "x"))));
            }
            case "c" -> { long m = Long.parseLong(a[2]); draft(chatId).materialId = m == 0 ? null : m; return orderDue(true); }
            case "d" -> {
                int days = Integer.parseInt(a[2]);
                draft(chatId).due = days < 0 ? null : LocalDate.now(props.zoneId()).plusDays(days);
                return orderChannel(true);
            }
            case "h" -> { draft(chatId).channel = a[2]; return orderConfirm(chatId); }
            case "ok" -> {
                OrderDraft d = draft(chatId);
                var p = catalog.productById(d.productId);
                String fil = d.materialId == null ? null : catalog.materialCode(d.materialId);
                var created = orders.create(new OrderService.NewOrder(null, d.channel, null, null, d.due, null, null,
                        List.of(new OrderService.NewItem(p.sku(), d.qty, null, null, fil)), null));
                orderDrafts.remove(chatId);
                return Reply.edit(created.message(), rows(List.of(b("🧾 주문 목록", "o:l"), b("➕ 하나 더", "ow:s"))));
            }
            default -> { return null; }
        }
    }

    private Reply orderQty(long chatId, boolean edit) {
        var p = catalog.productById(draft(chatId).productId);
        List<Button> qs = new ArrayList<>();
        for (int q : new int[]{1, 2, 3, 5, 10, 20, 30, 50}) qs.add(b(String.valueOf(q), "ow:q:" + q));
        List<List<Button>> r = grid(qs, 4);
        r.add(List.of(b("✏️ 직접 입력", "ow:qi")));
        r.add(List.of(b("← 상품 다시 선택", "ow:s"), b("✕ 취소", "x")));
        return Reply.of(edit, "➕ 주문 등록 2/5\n" + p.name() + " — 몇 개인가요?", r);
    }

    private Reply afterQty(long chatId, boolean edit) {
        OrderDraft d = draft(chatId);
        boolean hasFilament = catalog.productOptions().stream().anyMatch(o -> o.id() == d.productId && o.hasFilament());
        if (!hasFilament) return orderDue(edit);
        List<Button> cs = new ArrayList<>();
        cs.add(b("기본 색상", "ow:c:0"));
        for (var s : inventory.all()) {
            if (!"FILAMENT".equals(s.kind())) continue;
            cs.add(b(s.name() + " (" + Fmt.qty(s.available()) + s.unit() + ")", "ow:c:" + s.id()));
        }
        List<List<Button>> r = grid(cs, 2);
        r.add(List.of(b("✕ 취소", "x")));
        return Reply.of(edit, "➕ 주문 등록 3/5\n" + d.qty + "개 · 필라멘트 색상은요? (괄호 = 가용 재고)", r);
    }

    private Reply orderDue(boolean edit) {
        List<List<Button>> r = rows(
                List.of(b("오늘", "ow:d:0"), b("내일", "ow:d:1"), b("3일 후", "ow:d:3")),
                List.of(b("1주 후", "ow:d:7"), b("2주 후", "ow:d:14"), b("납기 없음", "ow:d:-1")),
                List.of(b("✕ 취소", "x")));
        return Reply.of(edit, "➕ 주문 등록 4/5\n납기(출고 마감)는 언제인가요?", r);
    }

    private Reply orderChannel(boolean edit) {
        List<Button> bs = CHANNELS.entrySet().stream().map(e -> b(e.getValue(), "ow:h:" + e.getKey())).toList();
        List<List<Button>> r = grid(bs, 2);
        r.add(List.of(b("✕ 취소", "x")));
        return Reply.of(edit, "➕ 주문 등록 5/5\n판매 채널은요?", r);
    }

    private Reply orderConfirm(long chatId) {
        OrderDraft d = draft(chatId);
        var p = catalog.productById(d.productId);
        String color = d.materialId == null ? "기본" : inventory.all().stream().filter(s -> s.id() == d.materialId)
                .map(InventoryService.Stock::name).findFirst().orElse("?");
        String text = "이대로 등록할까요?\n\n"
                + "상품: " + p.name() + " × " + d.qty + "\n"
                + "색상: " + color + "\n"
                + "납기: " + (d.due == null ? "없음" : d.due) + "\n"
                + "채널: " + CHANNELS.getOrDefault(d.channel, d.channel) + "\n"
                + "매출(정가 기준): " + Fmt.won(p.price().multiply(BigDecimal.valueOf(d.qty))) + "\n"
                + "출력 시간: " + Fmt.minutes((long) p.printMinutes() * d.qty);
        return Reply.edit(text, rows(List.of(b("✅ 등록", "ow:ok")), List.of(b("처음부터", "ow:s"), b("✕ 취소", "x"))));
    }

    // =================================================================== 재고

    private Reply stockCb(long chatId, String[] a) {
        switch (a[1]) {
            case "l" -> { return stockHome(true, null); }
            case "r" -> { return pickMaterial("📥 입고할 자재를 고르세요", "s:rm:"); }
            case "rm" -> { return receiveQty(Long.parseLong(a[2])); }
            case "rq" -> {
                String code = catalog.materialCode(Long.parseLong(a[2]));
                return stockHome(true, inventory.receive(code, new BigDecimal(a[3]), null));
            }
            case "ri" -> {
                pending.put(chatId, new Pending("STOCK_QTY", Map.of("mid", a[2])));
                return Reply.edit("입고 수량을 숫자로 보내주세요. (단가도 바꾸려면 '1000 22' 처럼 수량 단가)", rows(List.of(b("✕ 취소", "x"))));
            }
            case "a" -> { return pickMaterial("✏️ 보정할 자재를 고르세요 (승인 후 반영)", "s:am:"); }
            case "am" -> { return adjustDelta(Long.parseLong(a[2])); }
            case "aq" -> {
                List<Button> rs = new ArrayList<>();
                for (int i = 0; i < ADJUST_REASONS.size(); i++) rs.add(b(ADJUST_REASONS.get(i), "s:ar:" + a[2] + ":" + a[3] + ":" + i));
                List<List<Button>> r = grid(rs, 2);
                r.add(List.of(b("✕ 취소", "x")));
                return Reply.edit("사유를 골라주세요 (" + a[3] + ")", r);
            }
            case "ar" -> {
                String code = catalog.materialCode(Long.parseLong(a[2]));
                long aid = requests.requestAdjust(code, new BigDecimal(a[3]), ADJUST_REASONS.get(Integer.parseInt(a[4])));
                return Reply.edit("보정 승인 요청 #" + aid + "을 보냈어요 ↓", rows(List.of(b("← 재고", "s:l"))));
            }
            default -> { return null; }
        }
    }

    Reply stockHome(boolean edit, String result) {
        String text = (result == null ? "" : result + "\n\n") + inventory.text();
        return Reply.of(edit, text, rows(List.of(b("📥 입고", "s:r"), b("✏️ 보정", "s:a")), List.of(b("🔄 새로고침", "s:l"))));
    }

    private Reply pickMaterial(String title, String prefix) {
        List<Button> bs = new ArrayList<>();
        for (var s : inventory.all()) bs.add(b((s.belowSafety() ? "⚠️ " : "") + s.name() + " " + Fmt.qty(s.available()) + s.unit(), prefix + s.id()));
        List<List<Button>> r = grid(bs, 2);
        r.add(List.of(b("← 재고", "s:l")));
        return Reply.edit(title, r);
    }

    private Reply receiveQty(long mid) {
        var s = inventory.all().stream().filter(x -> x.id() == mid).findFirst().orElseThrow(() -> new BusinessException("자재 없음"));
        int[] qs = "g".equals(s.unit()) ? new int[]{250, 500, 1000, 3000} : new int[]{10, 20, 50, 100};
        List<Button> bs = new ArrayList<>();
        for (int q : qs) bs.add(b("+" + q + s.unit(), "s:rq:" + mid + ":" + q));
        return Reply.edit("📥 " + s.name() + " 몇 " + s.unit() + " 들어왔나요?\n지금 가용 " + Fmt.qty(s.available()) + s.unit(),
                rows(bs, List.of(b("✏️ 직접 입력", "s:ri:" + mid)), List.of(b("← 자재 다시 선택", "s:r"))));
    }

    private Reply adjustDelta(long mid) {
        var s = inventory.all().stream().filter(x -> x.id() == mid).findFirst().orElseThrow(() -> new BusinessException("자재 없음"));
        int[] ds = "g".equals(s.unit()) ? new int[]{-100, -50, -20, -10, 10, 50} : new int[]{-5, -2, -1, 1, 2, 5};
        List<Button> bs = new ArrayList<>();
        for (int d : ds) bs.add(b((d > 0 ? "+" : "") + d + s.unit(), "s:aq:" + mid + ":" + d));
        return Reply.edit("✏️ " + s.name() + " 얼마나 보정할까요? (현재고 " + Fmt.qty(s.onHand()) + s.unit() + ")",
                rows(bs.subList(0, 3), bs.subList(3, 6), List.of(b("← 자재 다시 선택", "s:a"))));
    }

    // =================================================================== 프린터

    private Reply printerCb(String[] a) {
        return switch (a[1]) {
            case "l" -> printerHome(true);
            case "m" -> maintenanceScreen(null);
            case "md" -> maintenanceScreen(maintenance.markDoneById(Long.parseLong(a[2])));
            default -> null;
        };
    }

    Reply printerHome(boolean edit) {
        long due = maintenance.all().stream().filter(MaintenanceService.Item::due).count();
        return Reply.of(edit, printers.statusText(), rows(List.of(b("🔄 새로고침", "p:l"), b("🔧 점검" + (due > 0 ? " ⚠️" + due : ""), "p:m"))));
    }

    private Reply maintenanceScreen(String result) {
        List<Button> bs = new ArrayList<>();
        for (var i : maintenance.all()) if (i.due()) bs.add(b("✅ " + i.printerCode() + " " + i.item() + " 완료", "p:md:" + i.id()));
        List<List<Button>> r = grid(bs, 1);
        r.add(List.of(b("← 프린터", "p:l")));
        return Reply.edit((result == null ? "" : result + "\n\n") + maintenance.text(), r);
    }

    // =================================================================== 문의

    private Reply leadCb(long chatId, String[] a) {
        switch (a[1]) {
            case "l" -> { return leadList(true); }
            case "v" -> { return leadDetail(Long.parseLong(a[2]), null); }
            case "st" -> {
                long id = Long.parseLong(a[2]);
                return leadDetail(id, inquiries.setStatus(id, InquiryService.STATUSES.get(Integer.parseInt(a[3])), null));
            }
            case "f" -> {
                long id = Long.parseLong(a[2]);
                var at = LocalDate.now(props.zoneId()).plusDays(Integer.parseInt(a[3])).atTime(10, 0).atZone(props.zoneId()).toOffsetDateTime();
                return leadDetail(id, inquiries.setFollowup(id, at, null));
            }
            case "n" -> {
                leadDrafts.put(chatId, new LeadDraft());
                pending.put(chatId, new Pending("LEAD_COMPANY", Map.of()));
                return Reply.edit("🏢 문의 등록 1/5\n업체명(또는 고객 이름)을 보내주세요.", rows(List.of(b("✕ 취소", "x"))));
            }
            case "sc" -> { pending.remove(chatId); return leadBusiness(true); }
            case "bt" -> {
                lead(chatId).businessType = BUSINESS.get(Integer.parseInt(a[2]));
                pending.put(chatId, new Pending("LEAD_REGION", Map.of()));
                return Reply.edit("🏢 문의 등록 4/5\n지역을 보내주세요 (예: 성수동)", rows(List.of(b("건너뛰기", "l:sr"), b("✕ 취소", "x"))));
            }
            case "sr" -> { pending.remove(chatId); return leadBudget(true); }
            case "bg" -> {
                LeadDraft d = lead(chatId);
                long id = inquiries.create(new InquiryService.NewInquiry(null, "manual", null, d.contact, d.company,
                        d.businessType, d.region, BUDGET.get(Integer.parseInt(a[2])), null));
                leadDrafts.remove(chatId);
                return leadDetail(id, "🏢 문의 #" + id + " 등록 · 내일 10시 후속 연락 일정을 만들었어요");
            }
            default -> { return null; }
        }
    }

    private LeadDraft lead(long chatId) {
        LeadDraft d = leadDrafts.get(chatId);
        if (d == null) throw new BusinessException("문의 등록이 만료됐어요. 다시 시작해 주세요.");
        return d;
    }

    Reply leadList(boolean edit) {
        var list = inquiries.open();
        StringBuilder sb = new StringBuilder("🏢 진행 중 문의 " + list.size() + "건\n");
        List<Button> bs = new ArrayList<>();
        for (var i : list) {
            sb.append("\n#").append(i.id()).append(" ").append(InquiryService.statusLabel(i.status())).append(" · ").append(InquiryService.label(i));
            if (i.nextFollowupAt() != null) sb.append(" · 연락 ").append(i.nextFollowupAt().atZoneSameInstant(props.zoneId()).toLocalDate().toString().substring(5));
            bs.add(b("#" + i.id() + " " + cut(InquiryService.label(i), 16), "l:v:" + i.id()));
        }
        if (list.isEmpty()) sb.append("\n진행 중인 문의가 없어요.");
        List<List<Button>> r = grid(bs, 2);
        r.add(List.of(b("➕ 문의 등록", "l:n"), b("🔄 새로고침", "l:l")));
        return Reply.of(edit, sb.toString(), r);
    }

    private Reply leadDetail(long id, String result) {
        var i = inquiries.get(id);
        String text = (result == null ? "" : result + "\n\n") + "🏢 " + inquiries.describe(i);
        return Reply.edit(text, rows(
                List.of(b("연락함", "l:st:" + id + ":1"), b("상담 중", "l:st:" + id + ":2"), b("견적", "l:st:" + id + ":3")),
                List.of(b("✅ 계약", "l:st:" + id + ":4"), b("무산", "l:st:" + id + ":5")),
                List.of(b("📞 내일", "l:f:" + id + ":1"), b("📞 3일 후", "l:f:" + id + ":3"), b("📞 1주 후", "l:f:" + id + ":7")),
                List.of(b("← 문의 목록", "l:l"))));
    }

    private Reply leadBusiness(boolean edit) {
        List<Button> bs = new ArrayList<>();
        for (int i = 0; i < BUSINESS.size(); i++) bs.add(b(BUSINESS.get(i), "l:bt:" + i));
        List<List<Button>> r = grid(bs, 4);
        r.add(List.of(b("✕ 취소", "x")));
        return Reply.of(edit, "🏢 문의 등록 3/5\n업종은요?", r);
    }

    private Reply leadBudget(boolean edit) {
        List<Button> bs = new ArrayList<>();
        for (int i = 0; i < BUDGET.size(); i++) bs.add(b(BUDGET.get(i), "l:bg:" + i));
        List<List<Button>> r = grid(bs, 3);
        r.add(List.of(b("✕ 취소", "x")));
        return Reply.of(edit, "🏢 문의 등록 5/5\n예상 예산은요?", r);
    }

    // =================================================================== 콘텐츠

    private Reply contentCb(long chatId, String[] a) {
        switch (a[1]) {
            case "l" -> { return contentList(true); }
            case "v" -> { return contentDetail(Long.parseLong(a[2]), null); }
            case "mv" -> {
                long id = Long.parseLong(a[2]);
                return contentDetail(id, content.setStatus(id, CONTENT_MOVES.get(Integer.parseInt(a[3]))));
            }
            case "pub" -> {
                pending.put(chatId, new Pending("CONTENT_URL", Map.of("id", a[2])));
                return Reply.edit("게시한 링크(URL)를 보내주세요.", rows(List.of(b("링크 없이 완료", "c:pubn:" + a[2]), b("✕ 취소", "x"))));
            }
            case "pubn" -> { pending.remove(chatId); return contentList(true, content.published(Long.parseLong(a[2]), null)); }
            case "m", "cs" -> {
                pending.put(chatId, new Pending("MEMO", Map.of("kind", a[1])));
                return Reply.edit("m".equals(a[1])
                                ? "✍️ 현장 메모를 한두 줄 보내주세요.\n예: 오늘 상가 배수 구배 문제 해결 → 꿀팁 릴스 초안을 만들어요"
                                : "🏗 시공 사례 메모를 보내주세요 (업종·평수·공사 내용·특징)\n→ 블로그·인스타·릴스 초안을 만들어요",
                        rows(List.of(b("✕ 취소", "x"))));
            }
            default -> { return null; }
        }
    }

    Reply contentList(boolean edit) {
        return contentList(edit, null);
    }

    private Reply contentList(boolean edit, String result) {
        var list = content.pipeline();
        StringBuilder sb = new StringBuilder((result == null ? "" : result + "\n\n") + "🎬 콘텐츠 " + list.size() + "개\n");
        List<Button> bs = new ArrayList<>();
        for (var i : list) {
            sb.append("\n#").append(i.id()).append(" ").append(ContentService.statusLabel(i.status())).append(" · ")
                    .append(domainLabel(i.domain())).append(" · ").append(cut(i.title(), 30));
            bs.add(b("#" + i.id() + " " + cut(i.title(), 16), "c:v:" + i.id()));
        }
        List<List<Button>> r = grid(bs, 2);
        r.add(List.of(b("✍️ 꿀팁 릴스 초안", "c:m"), b("🏗 시공 사례 초안", "c:cs")));
        r.add(List.of(b("🔄 새로고침", "c:l")));
        return Reply.of(edit, sb.toString(), r);
    }

    private Reply contentDetail(long id, String result) {
        var i = content.item(id);
        String text = (result == null ? "" : result + "\n\n") + "🎬 #" + id + " " + (i.title() == null ? "(제목 없음)" : i.title())
                + "\n" + domainLabel(i.domain()) + " · 지금: " + ContentService.statusLabel(i.status());
        return Reply.edit(text, rows(
                List.of(b("✂️ 편집 중으로", "c:mv:" + id + ":1"), b("🎉 게시 완료", "c:pub:" + id)),
                List.of(b("💡 아이디어로", "c:mv:" + id + ":0"), b("⏸ 보류", "c:mv:" + id + ":2"), b("🗑 드롭", "c:mv:" + id + ":3")),
                List.of(b("← 콘텐츠 목록", "c:l"))));
    }

    private static String domainLabel(String d) {
        return switch (d) {
            case "INTERIOR" -> "인테리어";
            case "MOLDMOLT" -> "MOLD MOLT";
            case "YOUTUBE" -> "유튜브";
            default -> d;
        };
    }

    // =================================================================== 공부

    private Reply studyCb(long chatId, String[] a) {
        switch (a[1]) {
            case "t" -> { return studyHome(true); }
            case "r" -> {
                int n = sendReviewCards(chatId);
                return Reply.edit(n == 0 ? "🎉 오늘 복습할 카드가 없어요" : "🔁 복습 카드 " + n + "개를 아래에 보냈어요 ↓", rows(List.of(b("← 공부", "st:t"))));
            }
            case "l" -> { return pickSubject("⏱ 어떤 과목을 공부했나요?", "st:ls:"); }
            case "ls" -> {
                String sid = a[2];
                List<Button> bs = new ArrayList<>();
                for (int m : new int[]{30, 60, 90, 120}) bs.add(b(Fmt.minutes(m), "st:lm:" + sid + ":" + m));
                return Reply.edit("⏱ " + study.subjectById(Long.parseLong(sid)).name() + " 몇 분 했나요?",
                        rows(bs, List.of(b("✏️ 직접 입력", "st:li:" + sid)), List.of(b("← 공부", "st:t"))));
            }
            case "lm" -> { return studyHome(true, study.logById(Long.parseLong(a[2]), Integer.parseInt(a[3]))); }
            case "li" -> {
                pending.put(chatId, new Pending("STUDY_MIN", Map.of("sid", a[2])));
                return Reply.edit("공부한 시간을 분 단위 숫자로 보내주세요. (예: 45)", rows(List.of(b("✕ 취소", "x"))));
            }
            case "w" -> { return pickSubject("📝 어떤 과목의 오답인가요?", "st:ws:"); }
            case "ws" -> {
                pending.put(chatId, new Pending("WRONG_Q", Map.of("sid", a[2])));
                return Reply.edit("📝 틀린 문제를 보내주세요. (사진 대신 핵심만 글로)", rows(List.of(b("✕ 취소", "x"))));
            }
            case "wk" -> {
                Pending p = pending.remove(chatId);
                if (p == null || !"WRONG_NOTE".equals(p.kind())) throw new BusinessException("오답 등록이 만료됐어요.");
                return studyHome(true, study.addWrongById(Long.parseLong(p.data().get("sid")), p.data().get("q"), null));
            }
            default -> { return null; }
        }
    }

    Reply studyHome(boolean edit) {
        return studyHome(edit, null);
    }

    private Reply studyHome(boolean edit, String result) {
        long due = Math.min(study.backlog(), props.study().dailyReviewCap());
        return Reply.of(edit, (result == null ? "" : result + "\n\n") + study.planText(), rows(
                List.of(b("⏱ 공부 기록", "st:l"), b("📝 오답 등록", "st:w")),
                List.of(b("🔁 오늘 복습 카드 " + due + "개", "st:r"))));
    }

    private Reply pickSubject(String title, String prefix) {
        var subjects = study.subjects();
        if (subjects.isEmpty()) return Reply.edit("등록된 과목이 없어요. 대시보드 > 등록 탭에서 추가해 주세요.", List.of());
        List<Button> bs = subjects.stream().map(s -> b(s.name(), prefix + s.id())).toList();
        List<List<Button>> r = grid(bs, 2);
        r.add(List.of(b("← 공부", "st:t")));
        return Reply.edit(title, r);
    }

    /** 복습 카드: 카드마다 [완료 / 내일로 / 건너뛰기 / 정답 보기] */
    public int sendReviewCards(long chatId) {
        var list = study.todayReviews();
        for (var r : list) {
            Reply card = reviewCard(r, false, false);
            api.sendMessage(chatId, card.text(), card.buttons());
        }
        return list.size();
    }

    private Reply reviewCard(StudyService.Review r, boolean showAnswer, boolean edit) {
        String text = "🔁 복습 [" + r.subject() + "] " + (r.stage() + 1) + "회차\n\nQ. " + r.question()
                + (showAnswer ? "\n\n💡 " + (r.note() == null ? "(해설 없음)" : r.note()) : "");
        List<List<Button>> bs = new ArrayList<>();
        bs.add(List.of(b("✅ 완료", "rv:" + r.id() + ":D"), b("⏰ 내일로", "rv:" + r.id() + ":S"), b("⏭ 건너뛰기", "rv:" + r.id() + ":K")));
        if (!showAnswer && r.note() != null) bs.add(List.of(b("💡 정답 보기", "rn:" + r.id())));
        return Reply.of(edit, text, bs);
    }

    /** 복습 버튼: 같은 카드를 결과로 바꾼다 (버튼 제거) */
    private Reply reviewCb(String[] a) {
        long id = Long.parseLong(a[1]);
        var r = study.pendingReview(id);
        String result = switch (a[2]) {
            case "D" -> study.reviewDone(id);
            case "S" -> study.reviewSnooze(id);
            case "K" -> study.reviewSkip(id);
            default -> throw new BusinessException("알 수 없는 버튼");
        };
        return Reply.edit("🔁 [" + r.subject() + "] " + r.question() + "\n\n" + result, List.of());
    }

    /** 승인 버튼: 같은 메시지에 요약 + 결과를 남기고 버튼은 없앤다 */
    private Reply approvalCb(long chatId, String[] a) {
        long id = Long.parseLong(a[1]);
        var ap = approvals.get(id);
        String head = "#" + id + " " + ApprovalService.label(ap.actionType()) + "\n\n" + cut(ap.summary(), 1500) + "\n\n";
        return switch (a[2]) {
            case "A" -> Reply.edit(head + approvals.decide(id, ApprovalService.Decision.APPROVE), List.of());
            case "H" -> Reply.edit(head + approvals.decide(id, ApprovalService.Decision.HOLD), rows(List.of(b("🟡 승인 대기 목록", "a:l"))));
            case "R" -> Reply.edit(head + approvals.decide(id, ApprovalService.Decision.REJECT), List.of());
            case "E" -> {
                expectRevision(chatId, id);
                yield Reply.edit(head + "✏️ 어떻게 고칠지 다음 메시지로 보내주세요.", List.of());
            }
            default -> null;
        };
    }

    // =================================================================== 명령어 (화면 바로가기)

    /** 명령어는 같은 화면을 여는 바로가기일 뿐, 처리 로직은 버튼 흐름과 공유한다. */
    private Reply command(long chatId, String text) {
        String[] head = text.split("\\s+", 2);
        String cmd = head[0].toLowerCase().replaceAll("@.*$", "");
        String rest = head.length > 1 ? head[1].trim() : "";
        return switch (cmd) {
            case "/today" -> today(false);
            case "/order" -> rest.startsWith("new") ? orderStart(chatId, false) : orderList(false);
            case "/stock" -> stockHome(false, null);
            case "/printer" -> printerHome(false);
            case "/maintenance" -> asNew(maintenanceScreen(null));
            case "/profit" -> Reply.send(profit.text(), rows(List.of(b("🧾 주문", "o:l"))));
            case "/lead" -> leadList(false);
            case "/content" -> contentList(false);
            case "/memo", "/case" -> {
                String kind = "/memo".equals(cmd) ? "m" : "cs";
                if (rest.isBlank()) {
                    pending.put(chatId, new Pending("MEMO", Map.of("kind", kind)));
                    yield Reply.send("✍️ 메모를 보내주세요.", rows(List.of(b("✕ 취소", "x"))));
                }
                yield contentList(false, "m".equals(kind) ? content.tipReelFromMemo(rest) : content.caseStudy(rest));
            }
            case "/study" -> studyHome(false);
            case "/wrong" -> asNew(pickSubject("📝 어떤 과목의 오답인가요?", "st:ws:"));
            case "/approvals" -> asNew(approvalsList(chatId));
            case "/ai" -> Reply.send(ai.enabled()
                    ? "🤖 AI 모델 " + props.ai().model() + "\n이번 달 사용 $" + ai.spentThisMonthUsd() + " / 상한 $" + props.ai().monthlyBudgetUsd()
                    : "🤖 AI 꺼짐 (ANTHROPIC_API_KEY 없음)", List.of());
            case "/help" -> Reply.send(HELP, List.of());
            default -> Reply.send("모르는 명령이에요. /help 또는 아래 메뉴를 써주세요.", List.of());
        };
    }

    /** 버튼 화면(edit)을 명령어로 열 때는 새 메시지로 보낸다 */
    private static Reply asNew(Reply r) {
        return Reply.send(r.text(), r.buttons());
    }

    static final String HELP = """
            📖 MJ OS 사용법

            1) 화면 아래 메뉴 버튼으로 대부분 할 수 있어요.
               📋 오늘 · ➕ 주문 등록 · 🧾 주문 · 📦 재고 · 🖨 프린터 · 🏢 문의 · 🎬 콘텐츠 · 📚 공부
               메뉴가 안 보이면 /menu

            2) 말로 보내도 돼요 (AI 키가 있을 때). 확인 버튼을 눌러야 실행돼요.
               예) 스마트스토어 붕어빵 흰색 10개 금요일까지
                   PLA 갈색 2kg 들어왔어
                   이번 달 순이익 얼마야?

            3) 바로가기 명령어
               /today /order /stock /printer /maintenance /profit
               /lead /content /study /wrong /approvals /ai
               /memo 현장 메모 → 꿀팁 릴스 초안
               /case 시공 사례 메모 → 채널별 초안
            """;

    // =================================================================== 글 입력 대기 처리

    private Reply onPendingText(long chatId, Pending p, String text) {
        switch (p.kind()) {
            case "REVISION" -> { return Reply.send(approvals.revise(Long.parseLong(p.data().get("id")), text), List.of()); }
            case "ORDER_QTY" -> {
                int q = parseInt(text);
                if (q <= 0) throw new BusinessException("1 이상으로 보내주세요");
                draft(chatId).qty = q;
                return afterQty(chatId, false);
            }
            case "STOCK_QTY" -> {
                String[] parts = text.split("\\s+");
                String code = catalog.materialCode(Long.parseLong(p.data().get("mid")));
                BigDecimal qty = new BigDecimal(parts[0].replaceAll("[^0-9.]", ""));
                BigDecimal cost = parts.length > 1 ? new BigDecimal(parts[1].replaceAll("[^0-9.]", "")) : null;
                return stockHome(false, inventory.receive(code, qty, cost));
            }
            case "STUDY_MIN" -> { return studyHome(false, study.logById(Long.parseLong(p.data().get("sid")), parseInt(text))); }
            case "WRONG_Q" -> {
                pending.put(chatId, new Pending("WRONG_NOTE", Map.of("sid", p.data().get("sid"), "q", text)));
                return Reply.send("💡 정답·해설을 보내주세요.", rows(List.of(b("해설 없이 저장", "st:wk"), b("✕ 취소", "x"))));
            }
            case "WRONG_NOTE" -> { return studyHome(false, study.addWrongById(Long.parseLong(p.data().get("sid")), p.data().get("q"), text)); }
            case "LEAD_COMPANY" -> {
                lead(chatId).company = text;
                pending.put(chatId, new Pending("LEAD_CONTACT", Map.of()));
                return Reply.send("🏢 문의 등록 2/5\n연락처를 보내주세요.", rows(List.of(b("건너뛰기", "l:sc"), b("✕ 취소", "x"))));
            }
            case "LEAD_CONTACT" -> { lead(chatId).contact = text; return leadBusiness(false); }
            case "LEAD_REGION" -> { lead(chatId).region = text; return leadBudget(false); }
            case "CONTENT_URL" -> { return contentList(false, content.published(Long.parseLong(p.data().get("id")), text)); }
            case "MEMO" -> {
                String result = "cs".equals(p.data().get("kind")) ? content.caseStudy(text) : content.tipReelFromMemo(text);
                return contentList(false, result);
            }
            default -> { return null; }
        }
    }
}
