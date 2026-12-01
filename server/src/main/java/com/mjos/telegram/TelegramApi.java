package com.mjos.telegram;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.mjos.config.MjosProperties;
import com.mjos.core.Json;
import com.mjos.core.Notifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** Telegram Bot API 얇은 래퍼. 웹훅 대신 long polling을 쓰므로 외부에 포트를 열 필요가 없다. */
@Component
public class TelegramApi {

    private static final Logger log = LoggerFactory.getLogger(TelegramApi.class);
    private static final int MAX_LEN = 4000;

    private final boolean enabled;
    private final RestClient http;
    private final Json json;
    private final DevConsole dev;

    public TelegramApi(MjosProperties props, Json json, DevConsole dev) {
        this.json = json;
        this.dev = dev;
        this.enabled = props.telegram() != null && props.telegram().enabled();
        var rf = new SimpleClientHttpRequestFactory();
        rf.setConnectTimeout(Duration.ofSeconds(10));
        rf.setReadTimeout(Duration.ofSeconds(60));
        this.http = RestClient.builder()
                .baseUrl("https://api.telegram.org/bot" + (enabled ? props.telegram().botToken() : "disabled"))
                .requestFactory(rf)
                .build();
    }

    public boolean enabled() {
        return enabled;
    }

    private JsonNode call(String method, ObjectNode body) {
        return http.post().uri("/" + method).body(body).retrieve().body(JsonNode.class);
    }

    public void deleteWebhook() {
        call("deleteWebhook", json.object());
    }

    public JsonNode getUpdates(long offset, int timeoutSec) {
        ObjectNode b = json.object().put("offset", offset).put("timeout", timeoutSec);
        b.putArray("allowed_updates").add("message").add("callback_query");
        return call("getUpdates", b).path("result");
    }

    /** 새 메시지 발송. 반환값은 message_id (실패/비활성 시 0). */
    public long sendMessage(long chatId, String text, List<List<Notifier.Button>> rows) {
        return send(chatId, text, rows == null || rows.isEmpty() ? null : inlineMarkup(rows), rows);
    }

    /** 화면 아래 고정 메뉴(Reply Keyboard)를 붙여서 발송 */
    public long sendWithKeyboard(long chatId, String text, List<List<String>> keyboard) {
        if (chatId == DevConsole.CHAT_ID) {
            dev.setKeyboard(keyboard);
            return dev.add(false, text, null);
        }
        ObjectNode markup = json.object();
        ArrayNode kb = markup.putArray("keyboard");
        for (var row : keyboard) {
            ArrayNode r = kb.addArray();
            for (var t : row) r.addObject().put("text", t);
        }
        markup.put("resize_keyboard", true).put("is_persistent", true);
        return send(chatId, text, markup, null);
    }

    private long send(long chatId, String text, ObjectNode markup, List<List<Notifier.Button>> rows) {
        if (chatId == DevConsole.CHAT_ID) {
            return dev.add(false, text, rows);
        }
        if (!enabled) {
            log.info("[telegram disabled] → {}: {}", chatId, text);
            return 0;
        }
        List<String> chunks = split(text);
        long lastId = 0;
        for (int i = 0; i < chunks.size(); i++) {
            ObjectNode b = json.object().put("chat_id", chatId).put("text", chunks.get(i));
            b.putObject("link_preview_options").put("is_disabled", true);
            if (i == chunks.size() - 1 && markup != null) b.set("reply_markup", markup);
            try {
                lastId = call("sendMessage", b).path("result").path("message_id").asLong();
            } catch (Exception e) {
                log.error("텔레그램 발송 실패", e);
            }
        }
        return lastId;
    }

    /** 기존 메시지를 제자리에서 바꾼다 (대화창이 쌓이지 않게) */
    public void editMessage(long chatId, long messageId, String text, List<List<Notifier.Button>> rows) {
        if (chatId == DevConsole.CHAT_ID) {
            dev.edit(messageId, text, rows);
            return;
        }
        if (!enabled) return;
        String t = text.length() > MAX_LEN ? text.substring(0, MAX_LEN) + "…" : text;
        ObjectNode b = json.object().put("chat_id", chatId).put("message_id", messageId).put("text", t);
        b.putObject("link_preview_options").put("is_disabled", true);
        b.set("reply_markup", rows == null || rows.isEmpty() ? emptyMarkup() : inlineMarkup(rows));
        try {
            call("editMessageText", b);
        } catch (Exception e) {
            // 내용이 같으면 Telegram 이 "message is not modified" 를 돌려준다 → 무시
            if (!String.valueOf(e.getMessage()).contains("not modified")) log.warn("메시지 수정 실패: {}", e.getMessage());
        }
    }

    private ObjectNode inlineMarkup(List<List<Notifier.Button>> rows) {
        ObjectNode markup = json.object();
        ArrayNode kb = markup.putArray("inline_keyboard");
        for (var row : rows) {
            if (row.isEmpty()) continue;
            ArrayNode r = kb.addArray();
            for (var btn : row) r.addObject().put("text", btn.text()).put("callback_data", btn.callbackData());
        }
        return markup;
    }

    private ObjectNode emptyMarkup() {
        ObjectNode m = json.object();
        m.putArray("inline_keyboard");
        return m;
    }

    public void answerCallback(String callbackId, String text) {
        if (!enabled || callbackId.startsWith("dev")) return;
        ObjectNode b = json.object().put("callback_query_id", callbackId);
        if (text != null) b.put("text", text.length() > 190 ? text.substring(0, 190) : text);
        try {
            call("answerCallbackQuery", b);
        } catch (Exception e) {
            log.warn("answerCallbackQuery 실패: {}", e.getMessage());
        }
    }

    /** 눌린 메시지의 버튼 제거 (중복 클릭 방지 UX) */
    public void removeButtons(long chatId, long messageId) {
        if (!enabled || chatId == DevConsole.CHAT_ID) return;
        ObjectNode b = json.object().put("chat_id", chatId).put("message_id", messageId);
        b.putObject("reply_markup").putArray("inline_keyboard");
        try {
            call("editMessageReplyMarkup", b);
        } catch (Exception e) {
            log.debug("버튼 제거 실패: {}", e.getMessage());
        }
    }

    static List<String> split(String text) {
        List<String> out = new ArrayList<>();
        String rest = text == null ? "" : text;
        while (rest.length() > MAX_LEN) {
            int cut = rest.lastIndexOf('\n', MAX_LEN);
            if (cut < MAX_LEN / 2) cut = MAX_LEN;
            out.add(rest.substring(0, cut));
            rest = rest.substring(cut).stripLeading();
        }
        out.add(rest);
        return out;
    }
}
