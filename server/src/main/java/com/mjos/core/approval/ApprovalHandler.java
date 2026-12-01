package com.mjos.core.approval;

import com.fasterxml.jackson.databind.JsonNode;

/** 승인 후 실제로 실행되는 작업. action_type 하나당 구현체 하나. */
public interface ApprovalHandler {

    String actionType();

    /** 승인되었을 때 실행. 반환값은 결과 메시지. 예외를 던지면 FAILED 처리. */
    String execute(JsonNode payload);

    /** [수정] 지시를 받았을 때. 지원하지 않으면 null 반환 → 거절 처리 후 다시 요청하라고 안내. */
    default String revise(long approvalId, JsonNode payload, String instruction) {
        return null;
    }

    /** 거절되었을 때 정리 작업(선택). */
    default void onRejected(JsonNode payload) {}
}
