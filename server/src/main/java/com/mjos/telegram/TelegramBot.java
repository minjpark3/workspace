package com.mjos.telegram;

import com.fasterxml.jackson.databind.JsonNode;
import com.mjos.ai.AiClient;
import com.mjos.config.MjosProperties;
import com.mjos.content.ContentService;
import com.mjos.core.AuditLog;
import com.mjos.core.BusinessException;
import com.mjos.core.Domain;
import com.mjos.core.Fmt;
import com.mjos.core.KeyValueStore;
import com.mjos.core.Notifier.Button;
import com.mjos.core.approval.ApprovalService;
import com.mjos.interior.InquiryService;
import com.mjos.printing.*;
import com.mjos.report.DashboardService;
import com.mjos.study.StudyService;
import jakarta.annotation.PreDestroy;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * 텔레그램 수신(long polling) + 명령 라우팅.
 * 보안: 허용된 chat_id 외의 모든 요청은 차단하고 audit 로그에 SECURITY로 남긴다.
 */
@Component
public class TelegramBot {

    private static final Pattern DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");
    private static final Pattern TIME = Pattern.compile("\\d{1,2}:\\d{2}");

    private final TelegramApi api;
    private final MjosProperties props;
    private final KeyValueStore kv;
    private final AuditLog audit;
    private final ApprovalService approvals;
    private final PrinterService printers;
    private final OrderService orders;
    private final InventoryService inventory;
    private final CatalogService catalog;
    private final ProfitService profit;
    private final MaintenanceService maintenance;
    private final ContentService content;
    private final InquiryService inquiries;
    private final StudyService study;
    private final DashboardService dashboard;
    private final AiClient ai;
    private final DevConsole dev;
    private final TelegramFlows flows;

    /** [수정] 버튼을 누른 뒤 다음 메시지를 수정 지시로 받기 위한 상태 (chatId → approvalId) */
    private volatile boolean running = true;
    private Thread poller;

    public TelegramBot(TelegramApi api, MjosProperties props, KeyValueStore kv, AuditLog audit,
                       @Lazy ApprovalService approvals, PrinterService printers, OrderService orders,
                       InventoryService inventory, CatalogService catalog, ProfitService profit,
                       MaintenanceService maintenance, ContentService content, InquiryService inquiries,
                       StudyService study, DashboardService dashboard, AiClient ai, DevConsole dev,
                       TelegramFlows flows) {
        this.api = api;
        this.props = props;
        this.kv = kv;
        this.audit = audit;
        this.approvals = approvals;
        this.printers = printers;
        this.orders = orders;
        this.inventory = inventory;
        this.catalog = catalog;
        this.profit = profit;
        this.maintenance = maintenance;
        this.content = content;
        this.inquiries = inquiries;
        this.study = study;
        this.dashboard = dashboard;
        this.ai = ai;
        this.dev = dev;
        this.flows = flows;
    }

    // ------------------------------------------------------------------ polling

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        if (!api.enabled()) {
            audit.info("telegram", "TELEGRAM_BOT_TOKEN 이 없어 봇을 시작하지 않습니다");
            return;
        }
        poller = Thread.ofVirtual().name("telegram-poller").start(this::loop);
    }

    @PreDestroy
    public void stop() {
        running = false;
        if (poller != null) poller.interrupt();
    }

    private void loop() {
        try {
            api.deleteWebhook();
        } catch (Exception e) {
            audit.error("telegram", "deleteWebhook 실패", e);
        }
        long offset = kv.get("telegram.offset").map(Long::parseLong).orElse(0L);
        while (running) {
            try {
                JsonNode updates = api.getUpdates(offset, 30);
                for (JsonNode u : updates) {
                    offset = u.path("update_id").asLong() + 1;
                    kv.put("telegram.offset", String.valueOf(offset)); // 처리 전에 커밋: 재시작해도 같은 업데이트 재실행 안 함
                    handle(u);
                }
            } catch (Exception e) {
                if (!running) return;
                audit.error("telegram", "polling 오류", e);
                sleep(5000);
            }
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    void handle(JsonNode u) {
        if (u.has("callback_query")) {
            JsonNode cq = u.get("callback_query");
            long chatId = cq.path("message").path("chat").path("id").asLong();
            long messageId = cq.path("message").path("message_id").asLong();
            if (!authorized(chatId, cq.path("from"))) return;
            api.answerCallback(cq.path("id").asText(), null);
            String data = cq.path("data").asText();
            TelegramFlows.Reply r = safelyReply(() -> flows.onCallback(chatId, data));
            if (r == null) {
                // 승인·복습 등 한 번 누르면 끝나는 버튼: 버튼을 지우고 결과를 새 메시지로
                String reply = safely(chatId, () -> onCallback(chatId, data));
                api.removeButtons(chatId, messageId);
                r = reply == null ? null : TelegramFlows.Reply.send(reply, List.of());
            }
            deliver(chatId, messageId, r);
        } else if (u.has("message")) {
            JsonNode m = u.get("message");
            long chatId = m.path("chat").path("id").asLong();
            if (!authorized(chatId, m.path("from"))) return;
            String text = m.path("text").asText("").trim();
            if (text.isEmpty()) return;
            deliver(chatId, 0, respond(chatId, text));
        }
    }

    private TelegramFlows.Reply respond(long chatId, String text) {
        TelegramFlows.Reply r = safelyReply(() -> flows.onText(chatId, text));
        if (r != null) return r;
        String reply = safely(chatId, () -> onText(chatId, text));
        return reply == null ? null : TelegramFlows.Reply.send(reply, List.of());
    }

    private void deliver(long chatId, long messageId, TelegramFlows.Reply r) {
        if (r == null || r.text() == null) return;
        if (r.keyboard()) api.sendWithKeyboard(chatId, r.text(), TelegramFlows.KEYBOARD);
        else if (r.edit() && messageId > 0) api.editMessage(chatId, messageId, r.text(), r.buttons());
        else api.sendMessage(chatId, r.text(), r.buttons());
    }

    private interface ReplyAction {
        TelegramFlows.Reply run() throws Exception;
    }

    private TelegramFlows.Reply safelyReply(ReplyAction a) {
        try {
            return a.run();
        } catch (BusinessException e) {
            return TelegramFlows.Reply.send("⚠️ " + e.getMessage(), List.of());
        } catch (Exception e) {
            audit.error("telegram", "화면 처리 실패", e);
            return TelegramFlows.Reply.send("🚨 처리 중 오류가 났어요: " + e.getClass().getSimpleName(), List.of());
        }
    }

    /** 테스트·관리용: 버튼 누르기 결과 */
    public TelegramFlows.Reply click(long chatId, String data) {
        TelegramFlows.Reply r = safelyReply(() -> flows.onCallback(chatId, data));
        if (r != null) return r;
        return TelegramFlows.Reply.send(safely(chatId, () -> onCallback(chatId, data)), List.of());
    }

    private List<List<Button>> menuFor(String reply) {
        return reply == MENU_TEXT ? mainMenu() : List.of();
    }

    private boolean authorized(long chatId, JsonNode from) {
        if (chatId == DevConsole.CHAT_ID && dev.enabled()) return true; // 로컬 웹 콘솔 전용
        List<Long> allowed = props.telegram().allowed();
        if (allowed.contains(chatId)) return true;
        audit.security("telegram", "미허가 접근 차단 chat_id=" + chatId + " user=" + from.path("username").asText("?"));
        if (allowed.isEmpty()) {
            // 최초 설정 모드: 허용 목록이 비어 있을 때만 본인 chat_id를 알려준다
            api.sendMessage(chatId, "MJ OS 설정 모드입니다.\n당신의 chat_id: " + chatId
                    + "\n.env 의 TELEGRAM_ALLOWED_CHAT_IDS 에 넣고 서버를 재시작하세요.", null);
        }
        return false;
    }

    private interface Action {
        String run() throws Exception;
    }

    private String safely(long chatId, Action a) {
        try {
            return a.run();
        } catch (BusinessException e) {
            return "⚠️ " + e.getMessage();
        } catch (Exception e) {
            audit.error("telegram", "명령 처리 실패", e);
            return "🚨 처리 중 오류가 났어요: " + e.getClass().getSimpleName() + " — 로그를 확인하세요.";
        }
    }

    // ------------------------------------------------------------------ text

    /** 텍스트 한 건 처리 결과 (테스트·관리용 진입점). */
    public String reply(long chatId, String text) {
        TelegramFlows.Reply r = respond(chatId, text);
        return r == null ? null : r.text();
    }

    String onText(long chatId, String text) {
        if (!text.startsWith("/")) {
            return null; // 자연어는 TelegramFlows 가 처리
        }
        String[] head = text.split("\\s+", 2);
        String cmd = head[0].toLowerCase().replaceAll("@.*$", "");
        String rest = head.length > 1 ? head[1].trim() : "";
        String[] a = rest.isEmpty() ? new String[0] : rest.split("\\s+");

        return switch (cmd) {
            case "/start", "/menu" -> MENU_TEXT;
            case "/help" -> HELP;
            case "/today" -> dashboard.morningReport();
            case "/printer" -> printers.statusText();
            case "/order" -> order(a, rest);
            case "/products" -> products();
            case "/stock" -> stock(a, rest);
            case "/profit" -> profit.text();
            case "/maintenance" -> maint(a, rest);
            case "/memo" -> requireText(rest, "/memo 현장 메모") ? content.tipReelFromMemo(rest) : null;
            case "/case" -> requireText(rest, "/case 시공 사례 메모") ? content.caseStudy(rest) : null;
            case "/content" -> contentCmd(a, rest);
            case "/lead" -> lead(a, rest);
            case "/study" -> studyCmd(chatId, a);
            case "/wrong" -> wrong(rest);
            case "/approvals" -> approvalsList(chatId);
            case "/ai" -> aiStatus();
            default -> "모르는 명령이에요. /help";
        };
    }

    private static boolean requireText(String rest, String usage) {
        if (rest.isBlank()) throw new BusinessException("사용법: " + usage);
        return true;
    }

    private static long id(String[] a, int idx, String usage) {
        if (a.length <= idx) throw new BusinessException("사용법: " + usage);
        try {
            return Long.parseLong(a[idx].replace("#", ""));
        } catch (NumberFormatException e) {
            throw new BusinessException("번호가 아니에요: " + a[idx] + " — 사용법: " + usage);
        }
    }

    private static String after(String rest, int tokens) {
        String[] parts = rest.split("\\s+", tokens + 1);
        return parts.length > tokens ? parts[tokens].trim() : "";
    }

    // /order
    private String order(String[] a, String rest) {
        if (a.length == 0) return orders.text();
        return switch (a[0]) {
            case "new" -> {
                String usage = "/order new SKU 수량 [필라멘트코드] [납기 YYYY-MM-DD]";
                if (a.length < 3) throw new BusinessException("사용법: " + usage);
                int qty;
                try {
                    qty = Integer.parseInt(a[2]);
                } catch (NumberFormatException e) {
                    throw new BusinessException("수량이 숫자가 아니에요 — " + usage);
                }
                String filament = null;
                LocalDate due = null;
                for (int i = 3; i < a.length; i++) {
                    if (DATE.matcher(a[i]).matches()) due = LocalDate.parse(a[i]);
                    else filament = a[i];
                }
                var created = orders.create(new OrderService.NewOrder(null, "direct", null, null, due, null, null,
                        List.of(new OrderService.NewItem(a[1], qty, null, filament, filament)), null));
                yield created.message();
            }
            case "cancel" -> {
                long id = id(a, 1, "/order cancel 주문번호");
                var o = orders.get(id);
                approvals.request(Domain.PRINTING, PrintingApprovalHandlers.ORDER_CANCEL,
                        "주문 #" + id + " 취소\n" + o.itemsText() + "\n매출 " + Fmt.won(o.salesAmount()) + "\n→ 예약 재고 해제, 캘린더 일정 삭제",
                        Map.of("orderId", id), Duration.ofDays(3));
                yield null; // 승인 요청 메시지가 따로 발송됨
            }
            case "done" -> orders.markPrinted(id(a, 1, "/order done 주문번호"));
            case "ship" -> orders.ship(id(a, 1, "/order ship 주문번호"));
            default -> {
                if (a[0].matches("#?\\d+")) {
                    var o = orders.get(id(a, 0, "/order 번호"));
                    yield "#" + o.id() + " [" + o.status() + "] " + o.itemsText() + "\n채널 " + o.channel()
                            + " · 매출 " + Fmt.won(o.salesAmount()) + "\n납기 " + o.dueDate() + " · 예상출고 " + o.estimatedShipDate();
                }
                yield "사용법: /order · /order new · /order done N · /order ship N · /order cancel N";
            }
        };
    }

    private String products() {
        var list = catalog.products();
        if (list.isEmpty()) return "등록된 상품이 없습니다. README의 '상품·자재 등록'을 참고하세요.";
        StringBuilder sb = new StringBuilder("🛍 상품 목록\n");
        list.forEach(p -> sb.append("- ").append(p.sku()).append(" ").append(p.name()).append(" ")
                .append(Fmt.won(p.price())).append(" · ").append(Fmt.minutes(p.printMinutes())).append('\n'));
        return sb.toString().trim();
    }

    // /stock
    private String stock(String[] a, String rest) {
        if (a.length == 0) return inventory.text();
        return switch (a[0]) {
            case "in" -> {
                if (a.length < 3) throw new BusinessException("사용법: /stock in 코드 수량 [단가]");
                yield inventory.receive(a[1], new BigDecimal(a[2]), a.length > 3 ? new BigDecimal(a[3]) : null);
            }
            case "adjust" -> {
                if (a.length < 4) throw new BusinessException("사용법: /stock adjust 코드 ±수량 사유");
                var s = inventory.byCode(a[1]);
                BigDecimal delta = new BigDecimal(a[2]);
                String reason = after(rest, 3);
                approvals.request(Domain.PRINTING, PrintingApprovalHandlers.STOCK_ADJUST,
                        "재고 수동 보정: " + s.name() + " " + (delta.signum() > 0 ? "+" : "") + Fmt.qty(delta) + s.unit()
                                + "\n사유: " + reason + "\n현재고 " + Fmt.qty(s.onHand()) + " → " + Fmt.qty(s.onHand().add(delta)) + s.unit(),
                        Map.of("code", s.code(), "delta", delta.toPlainString(), "reason", reason), Duration.ofDays(3));
                yield null;
            }
            default -> "사용법: /stock · /stock in 코드 수량 [단가] · /stock adjust 코드 ±수량 사유";
        };
    }

    private String maint(String[] a, String rest) {
        if (a.length == 0) return maintenance.text();
        if (a[0].equals("done") && a.length >= 3) return maintenance.markDone(a[1], after(rest, 2));
        return "사용법: /maintenance · /maintenance done P1S 노즐";
    }

    // /content
    private String contentCmd(String[] a, String rest) {
        if (a.length == 0) return content.text();
        return switch (a[0]) {
            case "new" -> {
                if (a.length < 4) throw new BusinessException("사용법: /content new MOLDMOLT|YOUTUBE|INTERIOR REEL|LONGFORM|TIP_REEL 제목");
                long id = content.createIdea(a[1], a[2], after(rest, 3));
                yield "🎬 콘텐츠 #" + id + " 아이디어 등록";
            }
            case "status" -> {
                if (a.length < 3) throw new BusinessException("사용법: /content status 번호 상태");
                yield content.setStatus(id(a, 1, "/content status 번호 상태"), a[2]);
            }
            case "done" -> content.published(id(a, 1, "/content done 번호 URL"), a.length > 2 ? a[2] : null);
            default -> "사용법: /content · /content new · /content status N 상태 · /content done N URL";
        };
    }

    // /lead
    private String lead(String[] a, String rest) {
        if (a.length == 0) return inquiries.text();
        return switch (a[0]) {
            case "new" -> {
                String[] f = Arrays.stream(after(rest, 1).split("\\|")).map(String::trim).toArray(String[]::new);
                if (f.length < 2) throw new BusinessException("사용법: /lead new 업체명 | 연락처 | 업종 | 지역 | 예산 | 메모");
                long id = inquiries.create(new InquiryService.NewInquiry(null, "manual", null, f[1], f[0],
                        f.length > 2 ? f[2] : null, f.length > 3 ? f[3] : null, f.length > 4 ? f[4] : null, f.length > 5 ? f[5] : null));
                yield "🏢 문의 #" + id + " 등록 · 내일 10시 후속 연락 일정 생성";
            }
            case "next" -> {
                long id = id(a, 1, "/lead next 번호 YYYY-MM-DD [HH:MM] [메모]");
                if (a.length < 3 || !DATE.matcher(a[2]).matches()) throw new BusinessException("사용법: /lead next 번호 YYYY-MM-DD [HH:MM] [메모]");
                LocalTime time = LocalTime.of(10, 0);
                int noteFrom = 3;
                if (a.length > 3 && TIME.matcher(a[3]).matches()) {
                    time = LocalTime.parse(a[3].length() == 4 ? "0" + a[3] : a[3]);
                    noteFrom = 4;
                }
                OffsetDateTime at = LocalDate.parse(a[2]).atTime(time).atZone(props.zoneId()).toOffsetDateTime();
                String note = after(rest, noteFrom);
                yield inquiries.setFollowup(id, at, note.isBlank() ? null : note);
            }
            case "status" -> {
                if (a.length < 3) throw new BusinessException("사용법: /lead status 번호 " + String.join("|", InquiryService.STATUSES) + " [메모]");
                String note = after(rest, 3);
                yield inquiries.setStatus(id(a, 1, "/lead status 번호 상태"), a[2], note.isBlank() ? null : note);
            }
            default -> {
                if (a[0].matches("#?\\d+")) yield inquiries.describe(inquiries.get(id(a, 0, "/lead 번호")));
                yield "사용법: /lead · /lead new · /lead next · /lead status";
            }
        };
    }

    // /study
    private String studyCmd(long chatId, String[] a) {
        if (a.length == 0) {
            flows.sendReviewCards(chatId);
            return study.planText();
        }
        return switch (a[0]) {
            case "log" -> {
                if (a.length < 3) throw new BusinessException("사용법: /study log 과목 분 [메모]");
                int min;
                try {
                    min = Integer.parseInt(a[2]);
                } catch (NumberFormatException e) {
                    throw new BusinessException("분은 숫자로: /study log 과목 분");
                }
                yield study.log(a[1], min, a.length > 3 ? String.join(" ", Arrays.copyOfRange(a, 3, a.length)) : null);
            }
            case "unit" -> {
                if (a.length < 3) throw new BusinessException("사용법: /study unit 과목 단원키워드");
                yield study.completeUnit(a[1], String.join(" ", Arrays.copyOfRange(a, 2, a.length)));
            }
            default -> "사용법: /study · /study log 과목 분 · /study unit 과목 단원";
        };
    }

    private String wrong(String rest) {
        String[] f = Arrays.stream(rest.split("\\|")).map(String::trim).toArray(String[]::new);
        if (f.length < 2 || f[0].isBlank()) throw new BusinessException("사용법: /wrong 과목 | 문제 | 메모(해설)");
        return study.addWrong(f[0], f[1], f.length > 2 ? f[2] : null);
    }

    /** 아침 보고 직후 / study 명령 시: 복습 카드마다 [완료 / 내일로 / 건너뛰기] */
    public void sendStudyToday() {
        for (Long chatId : props.telegram().allowed()) flows.sendReviewCards(chatId);
        if (dev.enabled()) flows.sendReviewCards(DevConsole.CHAT_ID);
    }


    private String approvalsList(long chatId) {
        var list = approvals.open();
        if (list.isEmpty()) return "🟢 승인 대기 없음";
        for (var a : list) {
            String summary = a.summary().length() > 1500 ? a.summary().substring(0, 1500) + "…" : a.summary();
            api.sendMessage(chatId, "🟡 #" + a.id() + " [" + a.status() + "] " + a.actionType() + "\n\n" + summary,
                    ApprovalService.buttons(a.id()));
        }
        return "승인 대기 " + list.size() + "건을 보냈어요.";
    }

    private String aiStatus() {
        if (!ai.enabled()) return "🤖 AI 비활성 (ANTHROPIC_API_KEY 없음)";
        return "🤖 AI 모델 " + props.ai().model() + "\n이번 달 사용 $" + ai.spentThisMonthUsd() + " / 상한 $" + props.ai().monthlyBudgetUsd();
    }

    // ------------------------------------------------------------------ callbacks

    String onCallback(long chatId, String data) {
        String[] p = data.split(":");
        switch (p[0]) {
            case "ap" -> {
                long id = Long.parseLong(p[1]);
                return switch (p[2]) {
                    case "A" -> approvals.decide(id, ApprovalService.Decision.APPROVE);
                    case "H" -> approvals.decide(id, ApprovalService.Decision.HOLD);
                    case "R" -> approvals.decide(id, ApprovalService.Decision.REJECT);
                    case "E" -> {
                        flows.expectRevision(chatId, id);
                        yield "✏️ #" + id + " 수정할 내용을 다음 메시지로 보내주세요.";
                    }
                    default -> null;
                };
            }
            case "rv" -> {
                long id = Long.parseLong(p[1]);
                return switch (p[2]) {
                    case "D" -> study.reviewDone(id);
                    case "S" -> study.reviewSnooze(id);
                    case "K" -> study.reviewSkip(id);
                    default -> null;
                };
            }
            case "rn" -> {
                return "💡 " + study.wrongNote(Long.parseLong(p[1]));
            }
            case "op" -> {
                return orders.markPrinted(Long.parseLong(p[1]));
            }
            case "m" -> {
                return switch (p[1]) {
                    case "1" -> printers.statusText() + "\n\n" + orders.text() + "\n\n재고 부족: " + inventory.shortageLine();
                    case "2" -> inquiries.text() + "\n\n팩트체크 대기 " + content.count("INTERIOR", "FACTCHECK") + "개 → /approvals";
                    case "3" -> content.text();
                    case "4" -> {
                        flows.sendReviewCards(chatId);
                        yield study.planText();
                    }
                    case "5" -> dashboard.morningReport();
                    default -> null;
                };
            }
            default -> {
                return null;
            }
        }
    }

    // ------------------------------------------------------------------ texts

    static final String MENU_TEXT = "MJ OS 메뉴";

    static List<List<Button>> mainMenu() {
        return List.of(
                List.of(new Button("1. 3D 프린터 사업", "m:1"), new Button("2. 인테리어 마케팅", "m:2")),
                List.of(new Button("3. 개인 브랜드", "m:3"), new Button("4. 공부 관리", "m:4")),
                List.of(new Button("5. 통합 대시보드", "m:5")));
    }

    static final String HELP = """
            📖 MJ OS 사용법

            대부분은 화면 아래 메뉴 버튼(📋 오늘 · ➕ 주문 등록 · 🧾 주문 · 📦 재고 · 🖨 프린터 · 🏢 문의 · 🎬 콘텐츠 · 📚 공부)으로 할 수 있어요.
            메뉴가 안 보이면 /menu. 아래 명령어는 빠르게 쓰고 싶을 때만.

            [통합]
            /menu  메인 메뉴
            /today  오늘 현황(아침 보고)
            /approvals  승인 대기 목록
            (일반 문장)  AI에게 질문 — 예: 필라멘트 부족한 거 알려줘

            [3D 프린터]
            /printer  프린터 상태
            /order  진행 주문 · /order 12  상세
            /order new SKU 수량 [필라멘트코드] [YYYY-MM-DD]
            /order done 12  출력 완료(재고 실차감)
            /order ship 12  발송 완료
            /order cancel 12  취소(승인 필요)
            /products  상품 목록
            /stock  재고 · /stock in 코드 수량 [단가]
            /stock adjust 코드 -30 실패출력  (승인 필요)
            /profit  매출·순이익
            /maintenance  점검 현황 · /maintenance done P1S 노즐

            [인테리어]
            /memo 현장 메모  → 꿀팁 릴스 초안 + 팩트체크
            /case 시공 사례 메모  → 채널별 초안
            /lead  문의 목록 · /lead 3  상세
            /lead new 업체 | 연락처 | 업종 | 지역 | 예산 | 메모
            /lead next 3 2026-12-05 14:00 메모
            /lead status 3 CONSULTING 메모

            [콘텐츠]
            /content  파이프라인
            /content new MOLDMOLT REEL 제목
            /content status 5 EDITING
            /content done 5 https://...

            [공부]
            /study  오늘 계획 + 복습 카드
            /study log 정처기 90
            /study unit 정처기 데이터베이스
            /wrong 정처기 | 문제 | 해설

            /ai  AI 사용량
            """;
}
