package com.mjos.core.home;

import org.springframework.stereotype.Service;

import java.util.Comparator;
import java.util.List;

/** 모든 영역의 할 일을 급한 순으로, 오늘 일정을 시간 순으로 모은다. */
@Service
public class HomeService {

    private final List<HomeProvider> providers;

    public HomeService(List<HomeProvider> providers) {
        this.providers = providers;
    }

    public List<Task> tasks() {
        return providers.stream().flatMap(p -> p.tasks().stream())
                .sorted(Comparator.comparing(Task::urgency))
                .toList();
    }

    public List<ScheduleItem> todaySchedule() {
        // "종일"을 먼저, 그다음 시간 순
        return providers.stream().flatMap(p -> p.todaySchedule().stream())
                .sorted(Comparator.comparing((ScheduleItem s) -> !s.time().equals("종일")).thenComparing(ScheduleItem::time))
                .toList();
    }
}
