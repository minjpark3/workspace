package com.mjos.core.home;

import com.mjos.calendar.CalEvent;
import com.mjos.calendar.CalendarService;
import com.mjos.config.MjosProperties;
import org.springframework.stereotype.Service;

import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;

/** 모든 영역의 할 일을 급한 순으로 모으고, 오늘 일정은 캘린더에서 오늘 것만 뽑는다. */
@Service
public class HomeService {

    private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("H:mm");

    private final List<HomeProvider> providers;
    private final CalendarService calendar;
    private final MjosProperties props;

    public HomeService(List<HomeProvider> providers, CalendarService calendar, MjosProperties props) {
        this.providers = providers;
        this.calendar = calendar;
        this.props = props;
    }

    public List<Task> tasks() {
        return providers.stream().flatMap(p -> p.tasks().stream())
                .sorted(Comparator.comparing(Task::urgency))
                .toList();
    }

    /** 종일 먼저, 그다음 시간 순 (캘린더 정렬 그대로) */
    public List<ScheduleItem> todaySchedule() {
        return calendar.day(calendar.today()).stream().map(this::item).toList();
    }

    private ScheduleItem item(CalEvent e) {
        boolean startsToday = !e.allDay() && e.firstDay(props.zoneId()).equals(calendar.today());
        String time = e.allDay() ? "종일" : startsToday ? HM.format(e.start().dateTime().atZoneSameInstant(props.zoneId())) : "~" + HM.format(e.end().dateTime().atZoneSameInstant(props.zoneId()));
        return new ScheduleItem(e.area(), time, e.title(), e.link());
    }
}
