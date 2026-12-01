package com.mjos.telegram;

import com.mjos.core.Notifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 로컬 개발용 "가짜 텔레그램 채팅방". mjos.dev-console=true 일 때만 켜진다 (LocalDevApplication 이 켬).
 * 이 chat_id 로 보내는 메시지는 텔레그램 대신 메모리에 쌓이고, /dev 웹 화면이 그걸 보여준다.
 * 메시지 수정(edit)과 하단 고정 메뉴(keyboard)도 흉내 낸다.
 */
@Component
public class DevConsole {

    public static final long CHAT_ID = -1L;

    /** id: 메시지 번호, seq: 마지막으로 바뀐 순번 (화면은 seq 로 변경분만 가져간다) */
    public record Msg(long id, long seq, boolean fromUser, String text, List<List<Notifier.Button>> buttons) {}

    public record Snapshot(long seq, List<Msg> messages, List<List<String>> keyboard) {}

    private final boolean enabled;
    private final Map<Long, Msg> messages = new LinkedHashMap<>();
    private List<List<String>> keyboard = List.of();
    private long nextId = 0;
    private long seq = 0;

    public DevConsole(@Value("${mjos.dev-console:false}") boolean enabled) {
        this.enabled = enabled;
    }

    public boolean enabled() {
        return enabled;
    }

    public synchronized long add(boolean fromUser, String text, List<List<Notifier.Button>> buttons) {
        long id = ++nextId;
        messages.put(id, new Msg(id, ++seq, fromUser, text, buttons == null ? List.of() : buttons));
        if (messages.size() > 300) messages.remove(messages.keySet().iterator().next());
        return id;
    }

    public synchronized void edit(long id, String text, List<List<Notifier.Button>> buttons) {
        Msg m = messages.get(id);
        if (m == null) {
            add(false, text, buttons);
            return;
        }
        messages.put(id, new Msg(id, ++seq, m.fromUser(), text, buttons == null ? List.of() : buttons));
    }

    public synchronized void setKeyboard(List<List<String>> kb) {
        keyboard = kb;
        seq++;
    }

    public synchronized Snapshot since(long after) {
        List<Msg> changed = new ArrayList<>();
        for (Msg m : messages.values()) if (m.seq() > after) changed.add(m);
        return new Snapshot(seq, changed, keyboard);
    }
}
