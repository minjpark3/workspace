package com.mjos.ai;

import com.anthropic.core.JsonValue;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.Tool;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.mjos.config.MjosProperties;
import com.mjos.content.ContentService;
import com.mjos.core.BusinessException;
import com.mjos.core.Fmt;
import com.mjos.core.Json;
import com.mjos.interior.InquiryService;
import com.mjos.printing.*;
import com.mjos.report.DashboardService;
import com.mjos.study.StudyService;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.TextStyle;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 자연어 입력 → AI가 '할 일 제안(도구 호출)' 또는 '답변'으로 정리 → 사용자가 버튼으로 확인해야 실행.
 *
 * 안전 장치
 *  - AI는 도구를 '호출'만 하고, 실제 실행은 이 클래스가 사용자 확인 후에 한다.
 *  - 실행 전에 코드·ID를 DB로 다시 검증하고, 확인 화면에는 사람이 읽는 이름으로 보여준다.
 *  - 주문 취소·재고 보정처럼 되돌리기 어려운 작업은 여기서도 바로 실행하지 않고 기존 승인 큐로 보낸다.
 *  - 제안(Plan)은 30분 뒤 만료되고, 한 번만 실행된다.
 */
@Service
public class IntentService {

    public record ToolCall(String name, JsonNode input) {}

    /** summary: 확인 화면에 보일 한국어 설명, error: 검증 실패 사유(있으면 실행 불가) */
    public record Action(String name, JsonNode input, String summary, String error) {
        public boolean valid() {
            return error == null;
        }
    }

    public record Plan(String id, String originalText, List<Action> actions, Instant createdAt) {
        public boolean executable() {
            return !actions.isEmpty() && actions.stream().allMatch(Action::valid);
        }
    }

    /** answer 가 있으면 질문에 대한 답, plan 이 있으면 확인이 필요한 제안 */
    public record Result(String answer, Plan plan) {}

    private static final Duration PLAN_TTL = Duration.ofMinutes(30);
    private static final Map<String, String> CHANNELS = Map.of("smartstore", "스마트스토어", "coupang", "쿠팡", "idus", "아이디어스", "direct", "직접 판매");

    private final Map<String, Plan> plans = new ConcurrentHashMap<>();

    private final AiClient ai;
    private final Json json;
    private final MjosProperties props;
    private final DashboardService dashboard;
    private final CatalogService catalog;
    private final InventoryService inventory;
    private final OrderService orders;
    private final PrintingRequests requests;
    private final MaintenanceService maintenance;
    private final InquiryService inquiries;
    private final ContentService content;
    private final StudyService study;

    public IntentService(AiClient ai, Json json, MjosProperties props, DashboardService dashboard, CatalogService catalog,
                         InventoryService inventory, OrderService orders, PrintingRequests requests,
                         MaintenanceService maintenance, InquiryService inquiries, ContentService content, StudyService study) {
        this.ai = ai;
        this.json = json;
        this.props = props;
        this.dashboard = dashboard;
        this.catalog = catalog;
        this.inventory = inventory;
        this.orders = orders;
        this.requests = requests;
        this.maintenance = maintenance;
        this.inquiries = inquiries;
        this.content = content;
        this.study = study;
    }

    public boolean enabled() {
        return ai.enabled();
    }

    // =================================================================== AI 호출

    public Result understand(String text) {
        if (!ai.enabled()) {
            return new Result("AI 키가 없어 자연어 입력은 꺼져 있어요. 아래 메뉴 버튼을 써주세요. (설정: .env 의 ANTHROPIC_API_KEY)", null);
        }
        Message res = ai.withTools("intent", SYSTEM, "[오늘] " + todayLine() + "\n\n[사용자 메시지]\n" + text
                + "\n\n[참고 데이터]\n" + context(), TOOLS, 4000);
        List<ToolCall> calls = new ArrayList<>();
        res.content().forEach(b -> b.toolUse().ifPresent(t -> calls.add(new ToolCall(t.name(), t._input().convert(JsonNode.class)))));
        String said = AiClient.text(res);
        if (calls.isEmpty()) return new Result(said.isBlank() ? "무슨 뜻인지 잘 모르겠어요. 조금 더 자세히 말해 주세요." : said, null);
        return new Result(null, plan(text, calls));
    }

    private String todayLine() {
        LocalDate d = LocalDate.now(props.zoneId());
        return d + " (" + d.getDayOfWeek().getDisplayName(TextStyle.FULL, Locale.KOREAN) + ")";
    }

    /** AI가 코드·ID를 고를 수 있게 넘기는 목록 + 질문 답변용 현황 스냅샷 */
    String context() {
        ObjectNode c = json.object();
        ArrayNode p = c.putArray("products");
        catalog.productOptions().forEach(x -> p.addObject().put("sku", x.sku()).put("name", x.name()).put("price", x.price()).put("uses_filament", x.hasFilament()));
        ArrayNode m = c.putArray("materials");
        inventory.all().forEach(x -> m.addObject().put("code", x.code()).put("name", x.name()).put("kind", x.kind()).put("unit", x.unit()));
        ArrayNode s = c.putArray("study_subjects");
        study.subjects().forEach(x -> s.addObject().put("id", x.id()).put("name", x.name()));
        ArrayNode mt = c.putArray("maintenance_items");
        maintenance.all().forEach(x -> mt.addObject().put("id", x.id()).put("printer", x.printerCode()).put("item", x.item()).put("due", x.due()));
        c.set("snapshot", json.read(dashboard.snapshotJson()));
        return json.write(c);
    }

    // =================================================================== 제안 만들기 (검증 + 요약)

    /** AI 결과(도구 호출 목록)를 검증해 확인용 Plan 으로 만든다. 테스트에서도 직접 호출한다. */
    public Plan plan(String originalText, List<ToolCall> calls) {
        List<Action> actions = new ArrayList<>();
        for (ToolCall c : calls) {
            try {
                actions.add(new Action(c.name(), c.input(), describe(c.name(), c.input()), null));
            } catch (BusinessException e) {
                actions.add(new Action(c.name(), c.input(), c.name(), e.getMessage()));
            } catch (Exception e) {
                actions.add(new Action(c.name(), c.input(), c.name(), "AI가 정리한 값이 올바르지 않아요 (" + e.getClass().getSimpleName() + ")"));
            }
        }
        Plan plan = new Plan(UUID.randomUUID().toString().substring(0, 8), originalText, actions, Instant.now());
        plans.put(plan.id(), plan);
        return plan;
    }

    public Plan get(String planId) {
        Plan p = plans.get(planId);
        if (p == null || p.createdAt().plus(PLAN_TTL).isBefore(Instant.now())) throw new BusinessException("이 제안은 만료됐거나 이미 실행됐어요. 다시 말해 주세요.");
        return p;
    }

    public void discard(String planId) {
        plans.remove(planId);
    }

    /** 한 번만 실행된다 (먼저 꺼내고 실행). */
    public List<String> execute(String planId) {
        Plan p = plans.remove(planId);
        if (p == null || p.createdAt().plus(PLAN_TTL).isBefore(Instant.now())) throw new BusinessException("이 제안은 만료됐거나 이미 실행됐어요. 다시 말해 주세요.");
        if (!p.executable()) throw new BusinessException("확인할 수 없는 항목이 있어 실행하지 않았어요. 다시 말해 주세요.");
        List<String> results = new ArrayList<>();
        for (Action a : p.actions()) {
            try {
                results.add(run(a.name(), a.input()));
            } catch (BusinessException e) {
                results.add("⚠️ " + a.summary() + " — " + e.getMessage());
            }
        }
        return results;
    }

    @Scheduled(fixedDelay = 600_000)
    public void expire() {
        Instant cut = Instant.now().minus(PLAN_TTL);
        plans.values().removeIf(p -> p.createdAt().isBefore(cut));
    }

    public static String confirmText(Plan p) {
        StringBuilder sb = new StringBuilder(p.actions().size() == 1 ? "이렇게 처리할까요?\n" : "이렇게 " + p.actions().size() + "가지를 처리할까요?\n");
        int i = 1;
        for (Action a : p.actions()) {
            sb.append('\n').append(p.actions().size() > 1 ? (i++) + ". " : "").append(a.summary());
            if (!a.valid()) sb.append("\n   ⚠️ ").append(a.error());
        }
        if (!p.executable()) sb.append("\n\n확인이 안 되는 항목이 있어 실행할 수 없어요. 상품명·자재명을 정확히 다시 말해 주세요.");
        return sb.toString();
    }

    // ---- 도구별 검증·요약
    private String describe(String name, JsonNode in) {
        return switch (name) {
            case "create_order" -> {
                var p = catalog.productBySku(str(in, "sku"));
                int qty = positive(in, "quantity");
                String color = opt(in, "filament_code") == null ? "기본 색상" : inventory.byCode(str(in, "filament_code")).name();
                LocalDate due = date(in, "due_date");
                String ch = channel(in);
                yield "🧾 주문 등록: " + p.name() + " × " + qty + " · " + color
                        + "\n   납기 " + (due == null ? "없음" : due) + " · " + CHANNELS.get(ch)
                        + (opt(in, "customer_name") == null ? "" : " · " + str(in, "customer_name"))
                        + " · 매출 " + Fmt.won(p.price().multiply(BigDecimal.valueOf(qty)));
            }
            case "receive_stock" -> {
                var s = inventory.byCode(str(in, "material_code"));
                yield "📥 입고: " + s.name() + " +" + Fmt.qty(dec(in, "quantity")) + s.unit()
                        + (opt(in, "unit_cost") == null ? "" : " (단가 " + Fmt.qty(dec(in, "unit_cost")) + "원)");
            }
            case "adjust_stock" -> {
                var s = inventory.byCode(str(in, "material_code"));
                BigDecimal d = dec(in, "delta");
                yield "✏️ 재고 보정 요청: " + s.name() + " " + (d.signum() > 0 ? "+" : "") + Fmt.qty(d) + s.unit()
                        + " (" + str(in, "reason") + ") — 승인 후 반영";
            }
            case "order_printed" -> "✅ 출력 완료 처리: 주문 #" + orderLine(in);
            case "order_shipped" -> "🚚 발송 완료: 주문 #" + orderLine(in);
            case "cancel_order" -> "🗑 주문 취소 요청: 주문 #" + orderLine(in) + " — 승인 후 취소";
            case "create_inquiry" -> "🏢 문의 등록: " + str(in, "company")
                    + joinOpt(" · ", opt(in, "contact"), opt(in, "business_type"), opt(in, "region"), opt(in, "budget"));
            case "update_inquiry" -> {
                var i = inquiries.get(id(in, "inquiry_id"));
                List<String> parts = new ArrayList<>();
                if (opt(in, "status") != null) {
                    String st = str(in, "status").toUpperCase();
                    if (!InquiryService.STATUSES.contains(st)) throw new BusinessException("알 수 없는 상태: " + st);
                    parts.add("상태 → " + InquiryService.statusLabel(st));
                }
                if (opt(in, "followup_date") != null) parts.add("다음 연락 " + date(in, "followup_date") + " " + time(in));
                if (opt(in, "note") != null) parts.add("메모: " + str(in, "note"));
                if (parts.isEmpty()) throw new BusinessException("무엇을 바꿀지 없어요");
                yield "🏢 문의 #" + i.id() + " " + InquiryService.label(i) + ": " + String.join(", ", parts);
            }
            case "log_study" -> "⏱ 공부 기록: " + study.subjectById(id(in, "subject_id")).name() + " " + positive(in, "minutes") + "분";
            case "add_wrong_answer" -> "📝 오답 등록 (" + study.subjectById(id(in, "subject_id")).name() + "): " + str(in, "question")
                    + (opt(in, "note") == null ? "" : "\n   해설: " + str(in, "note"));
            case "content_idea" -> "🎬 콘텐츠 아이디어 (" + domain(in) + "): " + str(in, "title");
            case "content_draft" -> "✍️ AI 초안 만들기 (" + ("CASE_STUDY".equals(opt(in, "kind")) ? "시공 사례" : "꿀팁 릴스") + "): " + str(in, "memo");
            case "maintenance_done" -> {
                long mid = id(in, "item_id");
                var it = maintenance.all().stream().filter(x -> x.id() == mid).findFirst().orElseThrow(() -> new BusinessException("점검 항목 없음"));
                yield "🔧 점검 완료: " + it.printerCode() + " " + it.item();
            }
            default -> throw new BusinessException("지원하지 않는 작업: " + name);
        };
    }

    // ---- 실행
    private String run(String name, JsonNode in) {
        return switch (name) {
            case "create_order" -> orders.create(new OrderService.NewOrder(null, channel(in), null, opt(in, "customer_name"),
                    date(in, "due_date"), null, null,
                    List.of(new OrderService.NewItem(str(in, "sku"), positive(in, "quantity"), null, null, opt(in, "filament_code"))), null)).message();
            case "receive_stock" -> inventory.receive(str(in, "material_code"), dec(in, "quantity"),
                    opt(in, "unit_cost") == null ? null : dec(in, "unit_cost"));
            case "adjust_stock" -> "보정 승인 요청 #" + requests.requestAdjust(str(in, "material_code"), dec(in, "delta"), str(in, "reason")) + "을 보냈어요";
            case "order_printed" -> orders.markPrinted(id(in, "order_id"));
            case "order_shipped" -> orders.ship(id(in, "order_id"));
            case "cancel_order" -> "취소 승인 요청 #" + requests.requestCancel(id(in, "order_id")) + "을 보냈어요";
            case "create_inquiry" -> "🏢 문의 #" + inquiries.create(new InquiryService.NewInquiry(null, "manual", null, opt(in, "contact"),
                    str(in, "company"), opt(in, "business_type"), opt(in, "region"), opt(in, "budget"), opt(in, "message"))) + " 등록";
            case "update_inquiry" -> {
                long iid = id(in, "inquiry_id");
                List<String> out = new ArrayList<>();
                if (opt(in, "status") != null) out.add(inquiries.setStatus(iid, str(in, "status"), opt(in, "note")));
                if (opt(in, "followup_date") != null) {
                    var at = date(in, "followup_date").atTime(time(in)).atZone(props.zoneId()).toOffsetDateTime();
                    out.add(inquiries.setFollowup(iid, at, opt(in, "status") == null ? opt(in, "note") : null));
                }
                yield String.join("\n", out);
            }
            case "log_study" -> study.logById(id(in, "subject_id"), positive(in, "minutes"));
            case "add_wrong_answer" -> study.addWrongById(id(in, "subject_id"), str(in, "question"), opt(in, "note"));
            case "content_idea" -> "🎬 콘텐츠 #" + content.createIdea(str(in, "domain"), opt(in, "content_type") == null ? "REEL" : str(in, "content_type"), str(in, "title")) + " 아이디어 등록";
            case "content_draft" -> "CASE_STUDY".equals(opt(in, "kind")) ? content.caseStudy(str(in, "memo")) : content.tipReelFromMemo(str(in, "memo"));
            case "maintenance_done" -> maintenance.markDoneById(id(in, "item_id"));
            default -> throw new BusinessException("지원하지 않는 작업: " + name);
        };
    }

    // ---- 입력값 도우미
    private static String opt(JsonNode in, String f) {
        JsonNode v = in.get(f);
        if (v == null || v.isNull()) return null;
        String s = v.asText().trim();
        return s.isEmpty() ? null : s;
    }

    private static String str(JsonNode in, String f) {
        String s = opt(in, f);
        if (s == null) throw new BusinessException(f + " 값이 없어요");
        return s;
    }

    private static int positive(JsonNode in, String f) {
        int v = (int) Math.round(Double.parseDouble(str(in, f)));
        if (v <= 0) throw new BusinessException(f + "는 1 이상이어야 해요");
        return v;
    }

    private static long id(JsonNode in, String f) {
        return Long.parseLong(str(in, f).replace("#", ""));
    }

    private static BigDecimal dec(JsonNode in, String f) {
        return new BigDecimal(str(in, f));
    }

    private static LocalDate date(JsonNode in, String f) {
        String s = opt(in, f);
        return s == null ? null : LocalDate.parse(s);
    }

    private static LocalTime time(JsonNode in) {
        String s = opt(in, "followup_time");
        return s == null ? LocalTime.of(10, 0) : LocalTime.parse(s.length() == 4 ? "0" + s : s);
    }

    private static String channel(JsonNode in) {
        String ch = opt(in, "channel");
        if (ch == null) return "direct";
        ch = ch.toLowerCase();
        if (!CHANNELS.containsKey(ch)) throw new BusinessException("알 수 없는 판매 채널: " + ch);
        return ch;
    }

    private static String domain(JsonNode in) {
        return switch (str(in, "domain").toUpperCase()) {
            case "INTERIOR" -> "인테리어";
            case "MOLDMOLT" -> "MOLD MOLT";
            case "YOUTUBE" -> "유튜브";
            default -> throw new BusinessException("알 수 없는 채널");
        };
    }

    private String orderLine(JsonNode in) {
        var o = orders.get(id(in, "order_id"));
        return o.id() + " " + o.itemsText();
    }

    private static String joinOpt(String prefix, String... parts) {
        StringBuilder sb = new StringBuilder();
        for (String p : parts) if (p != null) sb.append(prefix).append(p);
        return sb.toString();
    }

    // =================================================================== 프롬프트·도구 정의

    static final String SYSTEM = """
            너는 1인 사업자 MJ의 업무 시스템 'MJ OS'의 입력 도우미다. 사용자는 휴대폰으로 짧게 한국어 메시지를 보낸다.

            1) 데이터를 바꾸는 요청(주문 들어옴, 입고, 출력 끝남, 발송, 문의 받음, 상담 일정, 공부함, 틀린 문제, 콘텐츠 아이디어 등)이면
               알맞은 도구를 호출해 '제안'한다. 실제 실행은 사용자가 확인 버튼을 누른 뒤에 시스템이 한다.
               한 메시지에 여러 일이 있으면 도구를 여러 번 호출한다.
            2) 질문이면 도구를 호출하지 말고 [참고 데이터]의 snapshot 만 근거로 짧게 답한다. 없는 정보는 추측하지 말고 모른다고 한다.
            3) 상품 sku, 자재 code, 주문·문의·과목·점검 id 는 반드시 [참고 데이터]에 있는 값만 쓴다.
               이름이 애매하거나 목록에 없으면 도구를 호출하지 말고 어떤 것인지 되물어라. 값을 지어내지 마라.
            4) 날짜는 [오늘]을 기준으로 YYYY-MM-DD 로 계산한다 (예: '금요일까지' → 이번 주 금요일, 이미 지났으면 다음 주).
            5) 판매 채널: 스마트스토어/네이버 → smartstore, 쿠팡 → coupang, 아이디어스 → idus, 그 외·직접 → direct.
            6) 필라멘트 1kg = 1000g. 색상을 말하면 그 색의 FILAMENT 자재 code 를 filament_code 로 쓴다.
            7) 텔레그램 메시지이므로 답변은 짧게, 마크다운 표는 쓰지 않는다.
            """;

    private static Map<String, Object> s(String type, String desc) {
        return Map.of("type", type, "description", desc);
    }

    private static Map<String, Object> e(String desc, String... values) {
        return Map.of("type", "string", "description", desc, "enum", List.of(values));
    }

    private static Tool tool(String name, String desc, Map<String, Object> props, List<String> required) {
        var pb = Tool.InputSchema.Properties.builder();
        props.forEach((k, v) -> pb.putAdditionalProperty(k, JsonValue.from(v)));
        return Tool.builder().name(name).description(desc)
                .inputSchema(Tool.InputSchema.builder().properties(pb.build()).required(required).build())
                .build();
    }

    private static Map<String, Object> props(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    static final List<Tool> TOOLS = List.of(
            tool("create_order", "판매 주문 등록 (재고 예약·납기 일정 생성)", props(
                    "sku", s("string", "products 의 sku"),
                    "quantity", s("integer", "수량"),
                    "filament_code", s("string", "색상을 지정한 경우 FILAMENT 자재 code"),
                    "due_date", s("string", "출고 마감일 YYYY-MM-DD"),
                    "channel", e("판매 채널", "smartstore", "coupang", "idus", "direct"),
                    "customer_name", s("string", "고객 이름")), List.of("sku", "quantity")),
            tool("receive_stock", "자재 입고 (필라멘트 g, 부자재 개)", props(
                    "material_code", s("string", "materials 의 code"),
                    "quantity", s("number", "입고 수량 (필라멘트는 g)"),
                    "unit_cost", s("number", "이번 구매 단가 (원/단위), 말한 경우만")), List.of("material_code", "quantity")),
            tool("adjust_stock", "재고 수동 보정 (출력 실패·파손 손실 등). 승인 후 반영됨", props(
                    "material_code", s("string", "materials 의 code"),
                    "delta", s("number", "증감량. 줄어들면 음수"),
                    "reason", s("string", "사유")), List.of("material_code", "delta", "reason")),
            tool("order_printed", "주문 출력 완료 (예약 재고 실제 차감)", props("order_id", s("integer", "active_orders 의 id")), List.of("order_id")),
            tool("order_shipped", "주문 발송 완료", props("order_id", s("integer", "active_orders 의 id")), List.of("order_id")),
            tool("cancel_order", "주문 취소 요청 (승인 후 취소)", props("order_id", s("integer", "active_orders 의 id")), List.of("order_id")),
            tool("create_inquiry", "인테리어 신규 문의 등록", props(
                    "company", s("string", "업체명 또는 고객 이름"),
                    "contact", s("string", "연락처"),
                    "business_type", s("string", "업종 (카페, 음식점 등)"),
                    "region", s("string", "지역"),
                    "budget", s("string", "예산"),
                    "message", s("string", "문의 내용 요약")), List.of("company")),
            tool("update_inquiry", "기존 문의 상태 변경 또는 다음 연락 일정", props(
                    "inquiry_id", s("integer", "open_inquiries 의 id"),
                    "status", e("상태", "NEW", "CONTACTED", "CONSULTING", "QUOTED", "WON", "LOST"),
                    "followup_date", s("string", "다음 연락 날짜 YYYY-MM-DD"),
                    "followup_time", s("string", "다음 연락 시간 HH:MM"),
                    "note", s("string", "메모")), List.of("inquiry_id")),
            tool("log_study", "공부 시간 기록", props(
                    "subject_id", s("integer", "study_subjects 의 id"),
                    "minutes", s("integer", "분")), List.of("subject_id", "minutes")),
            tool("add_wrong_answer", "오답 노트 등록 (간격 반복 복습 예약)", props(
                    "subject_id", s("integer", "study_subjects 의 id"),
                    "question", s("string", "틀린 문제"),
                    "note", s("string", "정답·해설")), List.of("subject_id", "question")),
            tool("content_idea", "콘텐츠 아이디어 추가", props(
                    "domain", e("채널", "INTERIOR", "MOLDMOLT", "YOUTUBE"),
                    "content_type", e("형식", "REEL", "LONGFORM", "TIP_REEL", "CASE_STUDY"),
                    "title", s("string", "제목")), List.of("domain", "title")),
            tool("content_draft", "현장 메모로 인테리어 릴스/시공 사례 AI 초안 만들기 (팩트체크 승인 요청까지)", props(
                    "kind", e("종류", "TIP_REEL", "CASE_STUDY"),
                    "memo", s("string", "현장 메모 원문")), List.of("memo")),
            tool("maintenance_done", "프린터 점검 완료 기록", props("item_id", s("integer", "maintenance_items 의 id")), List.of("item_id")));
}
