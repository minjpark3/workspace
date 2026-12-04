package com.mjos.core.home;

import java.util.List;

/**
 * 홈 "지금 할 일" 한 줄. 모든 영역이 같은 모양으로 낸다.
 *
 * @param urgency RED(오늘·지남·부족) / ORANGE(내일·3일 넘게 방치) / NORMAL
 * @param actions 바로 처리 버튼 (보통 하나, 출력 중처럼 둘일 수도)
 * @param link    줄을 눌렀을 때 갈 화면 (예: orders/104)
 */
public record Task(Area area, Urgency urgency, String title, String detail, List<Action> actions, String link) {

    public enum Urgency { RED, ORANGE, NORMAL }

    /** @param kind 웹앱이 실행할 동작 이름 (예: order.pay), @param target 대상 id */
    public record Action(String label, String kind, String target) {}
}
