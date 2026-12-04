package com.mjos.core.home;

/** 홈 "오늘 일정" 한 줄. time 은 "14:00" 또는 "종일". */
public record ScheduleItem(Area area, String time, String title, String link) {}
