package com.mjos.core;

import com.mjos.config.MjosProperties;
import com.mjos.core.calendar.CalendarSync;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 4개 도메인의 마감·일정을 tasks_schedules 한 곳에 모은다.
 * 캘린더(외부 API)는 여기서 직접 부르지 않고 이벤트만 발행한다 → 트랜잭션이 커밋된 뒤에 {@link CalendarSync} 가 반영.
 * (DB가 롤백됐는데 캘린더에만 일정이 남거나, 느린 외부 호출이 DB 연결을 붙잡는 문제를 막는다)
 */
@Service
public class TaskScheduleService {

    public record Task(long id, String domain, String title, OffsetDateTime dueAt, boolean allDay, String status, int priority) {}

    private final JdbcClient jdbc;
    private final ApplicationEventPublisher events;
    private final MjosProperties props;

    public TaskScheduleService(JdbcClient jdbc, ApplicationEventPublisher events, MjosProperties props) {
        this.jdbc = jdbc;
        this.events = events;
        this.props = props;
    }

    /** ref(예: ORDER/12)당 하나의 일정만 유지. 이미 있으면 갱신. */
    public long upsertForRef(Domain domain, String refType, long refId, String title, String description,
                             OffsetDateTime dueAt, LocalDate allDayDate, int priority) {
        OffsetDateTime due = allDayDate != null ? allDayDate.atStartOfDay(props.zoneId()).toOffsetDateTime() : dueAt;
        boolean allDay = allDayDate != null;

        Optional<Existing> existing = jdbc.sql("select id, calendar_event_id from tasks_schedules where ref_type = ? and ref_id = ?")
                .params(refType, refId).query(Existing.class).optional();
        if (existing.isPresent()) {
            Existing ex = existing.get();
            jdbc.sql("update tasks_schedules set title=?, description=?, due_at=?, all_day=?, priority=?, status='OPEN', updated_at=now() where id=?")
                    .params(title, description, due, allDay, priority, ex.id()).update();
            events.publishEvent(new CalendarSync.TaskChanged(ex.id()));
            return ex.id();
        }
        long id = jdbc.sql("""
                insert into tasks_schedules(domain, title, description, due_at, all_day, priority, ref_type, ref_id)
                values (?,?,?,?,?,?,?,?) returning id""")
                .params(domain.name(), title, description, due, allDay, priority, refType, refId)
                .query(Long.class).single();
        events.publishEvent(new CalendarSync.TaskChanged(id));
        return id;
    }

    public long create(Domain domain, String title, OffsetDateTime dueAt, int priority) {
        long id = jdbc.sql("insert into tasks_schedules(domain, title, due_at, priority) values (?,?,?,?) returning id")
                .params(domain.name(), title, dueAt, priority).query(Long.class).single();
        if (dueAt != null) events.publishEvent(new CalendarSync.TaskChanged(id));
        return id;
    }

    public void closeForRef(String refType, long refId, boolean cancelled) {
        jdbc.sql("select id, calendar_event_id from tasks_schedules where ref_type = ? and ref_id = ?")
                .params(refType, refId).query(Existing.class).optional().ifPresent(ex -> {
                    jdbc.sql("update tasks_schedules set status=?, updated_at=now() where id=?")
                            .params(cancelled ? "CANCELLED" : "DONE", ex.id()).update();
                    if (cancelled) events.publishEvent(new CalendarSync.TaskChanged(ex.id()));
                });
    }

    public List<Task> openBetween(OffsetDateTime from, OffsetDateTime to) {
        return jdbc.sql("""
                select id, domain, title, due_at, all_day, status, priority from tasks_schedules
                where status = 'OPEN' and due_at >= ? and due_at < ? order by due_at""")
                .params(from, to).query(Task.class).list();
    }

    public List<Task> overdue(OffsetDateTime now) {
        return jdbc.sql("""
                select id, domain, title, due_at, all_day, status, priority from tasks_schedules
                where status = 'OPEN' and due_at < ? order by due_at""")
                .param(now).query(Task.class).list();
    }

    private record Existing(long id, String calendarEventId) {}
}
