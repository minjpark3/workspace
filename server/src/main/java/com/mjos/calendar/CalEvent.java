package com.mjos.calendar;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.mjos.core.home.Area;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;

/**
 * 캘린더 일정 한 개. 구글 캘린더 Event 와 같은 모양으로 둔다 (docs/features/07-calendar.md).
 *  - start / end : 종일이면 {date}, 아니면 {dateTime}. 종일의 end.date 는 다음 날(포함 안 함) — 구글 규칙과 같음
 *  - id     : 직접 넣은 일정은 32자 UUID(구글 일정 id 로 그대로 사용 가능), 기능 일정은 "3d-due-12" 처럼 매번 같은 값
 *  - source : mine(직접 넣음, 고칠 수 있음) / 3d / interior / promo (그 기능 화면에서 고침)
 */
public record CalEvent(String id, Area area, String title, String memo, boolean allDay, When start, When end,
                       String link, String source, boolean editable) {

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record When(LocalDate date, OffsetDateTime dateTime) {}

    /** 종일 일정. last 는 마지막 날(포함) */
    public static CalEvent allDay(String id, Area area, String title, String memo, LocalDate first, LocalDate last,
                                  String link, String source, boolean editable) {
        return new CalEvent(id, area, title, memo, true, new When(first, null), new When(last.plusDays(1), null), link, source, editable);
    }

    public static CalEvent timed(String id, Area area, String title, String memo, OffsetDateTime start, OffsetDateTime end,
                                 String link, String source, boolean editable) {
        return new CalEvent(id, area, title, memo, false, new When(null, start), new When(null, end), link, source, editable);
    }

    public LocalDate firstDay(ZoneId z) {
        return allDay ? start.date() : start.dateTime().atZoneSameInstant(z).toLocalDate();
    }

    /** 마지막 날(포함). 자정에 끝나는 일정은 그 전날까지 */
    public LocalDate lastDay(ZoneId z) {
        if (allDay) return end.date().minusDays(1);
        OffsetDateTime e = end.dateTime().isAfter(start.dateTime()) ? end.dateTime().minusNanos(1) : end.dateTime();
        return e.atZoneSameInstant(z).toLocalDate();
    }

    /** [from, to) 날짜 범위와 겹치는지 */
    public boolean overlaps(LocalDate from, LocalDate to, ZoneId z) {
        return firstDay(z).isBefore(to) && !lastDay(z).isBefore(from);
    }
}
