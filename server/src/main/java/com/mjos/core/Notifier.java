package com.mjos.core;

import java.util.List;

/** 알림 발송 추상화. 실제 구현은 텔레그램. 도메인 코드는 텔레그램을 직접 알지 못한다. */
public interface Notifier {

    record Button(String text, String callbackData) {}

    void send(String text);

    /** rows: 버튼 줄 목록 */
    void send(String text, List<List<Button>> rows);
}
