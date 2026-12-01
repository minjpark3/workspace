package com.mjos.telegram;

import com.mjos.config.MjosProperties;
import com.mjos.core.Notifier;
import org.springframework.stereotype.Component;

import java.util.List;

/** 허용된 chat_id 전원에게 발송 (보통 본인 1명). */
@Component
public class TelegramNotifier implements Notifier {

    private final TelegramApi api;
    private final MjosProperties props;
    private final DevConsole dev;

    public TelegramNotifier(TelegramApi api, MjosProperties props, DevConsole dev) {
        this.api = api;
        this.props = props;
        this.dev = dev;
    }

    @Override
    public void send(String text) {
        send(text, List.of());
    }

    @Override
    public void send(String text, List<List<Button>> rows) {
        List<Long> targets = props.telegram() == null ? List.of() : props.telegram().allowed();
        if (dev.enabled()) api.sendMessage(DevConsole.CHAT_ID, text, rows);
        if (targets.isEmpty()) {
            org.slf4j.LoggerFactory.getLogger(TelegramNotifier.class).info("[알림 대상 chat_id 없음] {}", text);
            return;
        }
        for (Long chatId : targets) api.sendMessage(chatId, text, rows);
    }
}
