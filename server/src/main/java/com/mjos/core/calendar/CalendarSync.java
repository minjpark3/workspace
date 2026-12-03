package com.mjos.core.calendar;

import com.mjos.config.MjosProperties;
import com.mjos.core.Domain;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.OffsetDateTime;

/**
 * DB(tasks_schedules)가 원본, Google Calendar 는 사본.
 * 트랜잭션이 커밋된 뒤(AFTER_COMMIT)에만 실행되므로 롤백된 작업은 캘린더에 절대 반영되지 않는다.
 * 트랜잭션 밖에서 일정이 바뀐 경우에도 동작하도록 fallbackExecution = true.
 * 이벤트에는 id 만 담고, 실행 시점에 DB 의 최신 상태를 다시 읽어 반영한다 (같은 일정이 여러 번 바뀌어도 결과가 같다).
 */
@Component
public class CalendarSync {

    public record TaskChanged(long taskId) {}

    private record Row(long id, String domain, String title, String description, OffsetDateTime dueAt,
                       boolean allDay, String status, String calendarEventId) {}

    private final JdbcClient jdbc;
    private final CalendarGateway calendar;
    private final MjosProperties props;

    public CalendarSync(JdbcClient jdbc, CalendarGateway calendar, MjosProperties props) {
        this.jdbc = jdbc;
        this.calendar = calendar;
        this.props = props;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void on(TaskChanged e) {
        if (!calendar.enabled()) return;
        Row r = jdbc.sql("""
                select id, domain, title, description, due_at, all_day, status, calendar_event_id
                from tasks_schedules where id = ?""").param(e.taskId()).query(Row.class).optional().orElse(null);
        if (r == null || r.dueAt() == null) return;

        if ("CANCELLED".equals(r.status())) {
            if (r.calendarEventId() != null) {
                calendar.delete(r.calendarEventId());
                jdbc.sql("update tasks_schedules set calendar_event_id = null where id = ?").param(r.id()).update();
            }
            return;
        }
        String label = switch (r.domain()) {
            case "PRINTING", "INTERIOR", "CONTENT", "STUDY", "CORE" -> Domain.valueOf(r.domain()).label;
            default -> r.domain();
        };
        var event = new CalendarGateway.Event("[" + label + "] " + r.title(), r.description(),
                r.allDay() ? null : r.dueAt(),
                r.allDay() ? r.dueAt().atZoneSameInstant(props.zoneId()).toLocalDate() : null);
        if (r.calendarEventId() != null) {
            calendar.update(r.calendarEventId(), event);
        } else {
            calendar.create(event).ifPresent(id ->
                    jdbc.sql("update tasks_schedules set calendar_event_id = ? where id = ?").params(id, r.id()).update());
        }
    }
}
