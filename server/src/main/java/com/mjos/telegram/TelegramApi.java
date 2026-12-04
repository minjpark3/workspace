package com.mjos.telegram;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.mjos.config.MjosProperties;
import com.mjos.core.Json;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Duration;

/**
 * Telegram Bot API 발송 전용 래퍼. v2 에서 텔레그램은 알림 용도로만 쓴다 (화면은 웹앱).
 * 토큰이 없으면 보내지 않고 로그만 남긴다.
 */
@Component
public class TelegramApi {

    private static final Logger log = LoggerFactory.getLogger(TelegramApi.class);
    private static final int MAX_LEN = 4000;

    private final boolean enabled;
    private final RestClient http;
    private final Json json;

    public TelegramApi(MjosProperties props, Json json) {
        this.json = json;
        this.enabled = props.telegram() != null && props.telegram().enabled();
        var rf = new SimpleClientHttpRequestFactory();
        rf.setConnectTimeout(Duration.ofSeconds(10));
        rf.setReadTimeout(Duration.ofSeconds(20));
        this.http = RestClient.builder()
                .baseUrl("https://api.telegram.org/bot" + (enabled ? props.telegram().botToken() : "disabled"))
                .requestFactory(rf)
                .build();
    }

    public boolean enabled() {
        return enabled;
    }

    public void send(long chatId, String text) {
        if (!enabled) {
            log.info("[telegram disabled] → {}: {}", chatId, text);
            return;
        }
        String t = text.length() > MAX_LEN ? text.substring(0, MAX_LEN) + "…" : text;
        ObjectNode b = json.object().put("chat_id", chatId).put("text", t);
        b.putObject("link_preview_options").put("is_disabled", true);
        try {
            http.post().uri("/sendMessage").body(b).retrieve().toBodilessEntity();
        } catch (Exception e) {
            log.error("텔레그램 발송 실패", e);
        }
    }
}
