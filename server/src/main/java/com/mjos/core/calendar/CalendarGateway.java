package com.mjos.core.calendar;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Optional;

/** Spring → Google Calendar 단방향 동기화. 캘린더가 원본이 아니라 DB가 원본이다. */
public interface CalendarGateway {

    record Event(String title, String description, OffsetDateTime start, LocalDate allDayDate) {}

    /** 생성된 이벤트 id. 비활성화 상태면 empty. */
    Optional<String> create(Event event);

    void update(String eventId, Event event);

    void delete(String eventId);

    boolean enabled();
}
