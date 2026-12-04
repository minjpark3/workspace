package com.mjos.telegram;

import com.mjos.config.MjosProperties;
import com.mjos.core.Notifier;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** 허용된 chat_id 전원에게 알림 발송 (보통 본인 1명). */
@Component
public class TelegramNotifier implements Notifier {

    private final TelegramApi api;
    private final MjosProperties props;

    public TelegramNotifier(TelegramApi api, MjosProperties props) {
        this.api = api;
        this.props = props;
    }

    @Override
    public void send(String text) {
        var targets = props.telegram() == null ? java.util.List.<Long>of() : props.telegram().allowed();
        if (targets.isEmpty()) {
            LoggerFactory.getLogger(TelegramNotifier.class).info("[알림 대상 chat_id 없음] {}", text);
            return;
        }
        targets.forEach(id -> api.send(id, text));
    }
}
