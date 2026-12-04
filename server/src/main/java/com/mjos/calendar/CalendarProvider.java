package com.mjos.calendar;

import java.time.LocalDate;
import java.util.List;

/**
 * 각 기능이 구현한다. 기능의 일정(출고 마감, 문의 확인 …)은 저장하지 않고 현재 상태에서 매번 계산한다.
 * from 포함 ~ to 제외 날짜 범위와 겹치는 일정만 돌려준다.
 */
public interface CalendarProvider {
    List<CalEvent> events(LocalDate from, LocalDate to);
}
