package com.mjos.core.home;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 홈: 모든 영역의 지금 할 일 + 오늘 일정 */
@RestController
@RequestMapping("/api/home")
public class HomeController {

    public record Home(List<Task> tasks, List<ScheduleItem> schedule) {}

    private final HomeService home;

    public HomeController(HomeService home) {
        this.home = home;
    }

    @GetMapping
    public Home get() {
        return new Home(home.tasks(), home.todaySchedule());
    }
}
