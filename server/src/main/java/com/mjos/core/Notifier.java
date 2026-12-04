package com.mjos.core;

/** 알림 발송 추상화 (구현: 텔레그램). 도메인 코드는 텔레그램을 직접 알지 못한다. */
public interface Notifier {
    void send(String text);
}
