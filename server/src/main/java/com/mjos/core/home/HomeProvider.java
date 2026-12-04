package com.mjos.core.home;

import java.util.List;

/**
 * 각 기능이 구현한다. 새 기능을 추가하면 이것만 구현하면 홈에 할 일·일정이 모인다.
 * 할 일은 저장하지 않고 현재 상태에서 매번 계산한다 (항상 실제와 일치).
 */
public interface HomeProvider {
    List<Task> tasks();

    List<ScheduleItem> todaySchedule();
}
