package com.mjos.core;

import java.util.List;
import java.util.Map;

/**
 * 사유 목록 (docs/features/01-orders-inventory.md "사유 목록"과 같은 내용).
 * 되돌리기 어려운 일은 모두 이 목록에서 사유를 골라야 한다. 나중에 "어떤 이유가 많은지" 통계에 쓴다.
 */
public final class Reasons {
    private Reasons() {}

    public enum Kind { ORDER_CANCEL, STOCK_OUT, UNDO, PRINT_FAIL }

    public static final Map<Kind, List<String>> LIST = Map.of(
            Kind.ORDER_CANCEL, List.of("고객 변심", "입금 안 됨", "재료·부자재 부족", "제작 불가 (모델·사이즈)", "중복 입력", "기타"),
            Kind.STOCK_OUT, List.of("출력 실패", "파손·불량", "샘플·개인 사용", "실사 보정 (세어보니 다름)"),
            Kind.UNDO, List.of("잘못 입력 (항목 착오)", "수량 착오", "중복 입력", "기타"),
            Kind.PRINT_FAIL, List.of("노즐 막힘·압출 불량", "베드 안착 불량", "스파게티·지지대", "필라멘트 엉킴·끊김", "정전·기기 오류", "기타"));

    /** 목록에 있는 사유인지 확인하고 그대로 돌려준다. */
    public static String require(Kind kind, String reason) {
        if (reason == null || !LIST.get(kind).contains(reason)) {
            throw new BusinessException("사유를 목록에서 골라주세요");
        }
        return reason;
    }
}
