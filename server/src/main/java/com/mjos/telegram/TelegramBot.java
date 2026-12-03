package com.mjos.telegram;

import com.fasterxml.jackson.databind.JsonNode;
import com.mjos.config.MjosProperties;
import com.mjos.core.AuditLog;
import com.mjos.core.BusinessException;
import com.mjos.core.KeyValueStore;
import jakarta.annotation.PreDestroy;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 텔레그램 '전송 계층'만 담당한다: 수신(long polling) → 허용된 chat_id 확인 → 화면 처리 위임 → 결과 전송.
 * 무엇을 보여주고 무엇을 실행할지는 전부 {@link TelegramFlows} 가 정한다.
 * 보안: 허용된 chat_id 외의 모든 요청은 차단하고 audit 로그에 SECURITY 로 남긴다.
 */
@Component
public class TelegramBot {

    private final TelegramApi api;
    private final MjosProperties props;
    private final KeyValueStore kv;
    private final AuditLog audit;
    private final DevConsole dev;
    private final TelegramFlows flows;

    private volatile boolean running = true;
    private Thread poller;

    public TelegramBot(TelegramApi api, MjosProperties props, KeyValueStore kv, AuditLog audit, DevConsole dev,
                       TelegramFlows flows) {
        this.api = api;
        this.props = props;
        this.kv = kv;
        this.audit = audit;
        this.dev = dev;
        this.flows = flows;
    }

    // ------------------------------------------------------------------ 수신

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
                    // 처리 '전에' 저장: 처리 중 서버가 죽으면 그 메시지는 유실되지만(최대 1회 처리),
                    // 재시작 후 같은 명령(예: 입고)이 두 번 실행되는 일은 없다.
                    kv.put("telegram.offset", String.valueOf(offset));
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
            deliver(chatId, messageId, click(chatId, cq.path("data").asText()));
        } else if (u.has("message")) {
            JsonNode m = u.get("message");
            long chatId = m.path("chat").path("id").asLong();
            if (!authorized(chatId, m.path("from"))) return;
            String text = m.path("text").asText("").trim();
            if (text.isEmpty()) return;
            deliver(chatId, 0, respond(chatId, text));
        }
    }

    private boolean authorized(long chatId, JsonNode from) {
        if (chatId == DevConsole.CHAT_ID && dev.enabled()) return true; // 로컬 웹 콘솔 전용
        List<Long> allowed = props.telegram().allowed();
        if (allowed.contains(chatId)) return true;
        audit.security("telegram", "미허가 접근 차단 chat_id=" + chatId + " user=" + from.path("username").asText("?"));
        if (allowed.isEmpty()) {
            // 최초 설정 모드: 허용 목록이 비어 있을 때만 본인 chat_id 를 알려준다
            api.sendMessage(chatId, "MJ OS 설정 모드입니다.\n당신의 chat_id: " + chatId
                    + "\n.env 의 TELEGRAM_ALLOWED_CHAT_IDS 에 넣고 서버를 재시작하세요.", null);
        }
        return false;
    }

    // ------------------------------------------------------------------ 처리 위임 + 전송

    /** 글(명령어·메뉴 버튼·자연어) 한 건 처리. 테스트에서도 이 진입점을 쓴다. */
    public TelegramFlows.Reply respond(long chatId, String text) {
        return safely(() -> flows.onText(chatId, text));
    }

    /** 버튼 한 번 누르기. 테스트에서도 이 진입점을 쓴다. */
    public TelegramFlows.Reply click(long chatId, String data) {
        return safely(() -> {
            TelegramFlows.Reply r = flows.onCallback(chatId, data);
            return r != null ? r : TelegramFlows.Reply.send("이 버튼은 더 이상 쓸 수 없어요. /menu", List.of());
        });
    }

    /** 테스트 편의: 글 처리 결과의 본문만 */
    public String reply(long chatId, String text) {
        TelegramFlows.Reply r = respond(chatId, text);
        return r == null ? null : r.text();
    }

    /** 아침 보고 직후: 복습 카드 발송 */
    public void sendStudyToday() {
        for (Long chatId : props.telegram().allowed()) flows.sendReviewCards(chatId);
        if (dev.enabled()) flows.sendReviewCards(DevConsole.CHAT_ID);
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

    private TelegramFlows.Reply safely(ReplyAction a) {
        try {
            return a.run();
        } catch (BusinessException e) {
            return TelegramFlows.Reply.send("⚠️ " + e.getMessage(), List.of());
        } catch (Exception e) {
            audit.error("telegram", "처리 실패", e);
            return TelegramFlows.Reply.send("🚨 처리 중 오류가 났어요: " + e.getClass().getSimpleName() + " — 로그를 확인하세요.", List.of());
        }
    }
}
