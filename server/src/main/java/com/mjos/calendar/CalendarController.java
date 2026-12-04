package com.mjos.calendar;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;

/**
 * 캘린더 API (웹앱용)
 *  GET    /api/calendar?from=2026-12-01&to=2027-01-01   [from, to) 날짜의 모든 일정 (직접 넣은 것 + 각 기능)
 *  POST   /api/calendar/events                           새 일정 {title, area, memo, allDay, date, endDate, startTime, endTime}
 *  PUT    /api/calendar/events/{id}                      고치기 (직접 넣은 일정만)
 *  DELETE /api/calendar/events/{id}                      지우기 (직접 넣은 일정만)
 */
@RestController
@RequestMapping("/api/calendar")
public class CalendarController {

    private final CalendarService calendar;

    public CalendarController(CalendarService calendar) {
        this.calendar = calendar;
    }

    @GetMapping
    public List<CalEvent> range(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return calendar.range(from, to);
    }

    @PostMapping("/events")
    public CalEvent create(@RequestBody CalendarService.Input in) {
        return calendar.create(in);
    }

    @PutMapping("/events/{id}")
    public CalEvent update(@PathVariable String id, @RequestBody CalendarService.Input in) {
        return calendar.update(id, in);
    }

    @DeleteMapping("/events/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable String id) {
        calendar.delete(id);
    }
}
