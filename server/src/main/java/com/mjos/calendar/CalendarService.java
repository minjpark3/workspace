package com.mjos.calendar;

import com.mjos.config.MjosProperties;
import com.mjos.core.BusinessException;
import com.mjos.core.home.Area;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Stream;

/** 직접 넣은 일정(calendar_events) + 각 기능의 일정을 한 목록으로 모은다. */
@Service
public class CalendarService {

    /** 새 일정·고치기. 종일이면 date~endDate(포함), 아니면 date 의 startTime~endTime (끝 없으면 1시간) */
    public record Input(String title, Area area, String memo, boolean allDay, LocalDate date, LocalDate endDate,
                        LocalTime startTime, LocalTime endTime) {}

    private static final Comparator<CalEvent> ORDER = Comparator.comparing((CalEvent e) -> !e.allDay())
            .thenComparing(e -> e.allDay() ? e.start().date().atStartOfDay().toInstant(ZoneOffset.UTC) : e.start().dateTime().toInstant())
            .thenComparing(CalEvent::title);

    private final JdbcClient jdbc;
    private final MjosProperties props;
    private final List<CalendarProvider> providers;

    public CalendarService(JdbcClient jdbc, MjosProperties props, List<CalendarProvider> providers) {
        this.jdbc = jdbc;
        this.props = props;
        this.providers = providers;
    }

    public LocalDate today() {
        return LocalDate.now(props.zoneId());
    }

    /** [from, to) 날짜 범위의 모든 일정. 종일 먼저, 그다음 시작 순 */
    public List<CalEvent> range(LocalDate from, LocalDate to) {
        if (from == null || to == null || !to.isAfter(from)) throw new BusinessException("날짜 범위가 잘못됐어요");
        if (ChronoUnit.DAYS.between(from, to) > 400) throw new BusinessException("한 번에 400일까지만 볼 수 있어요");
        ZoneId z = props.zoneId();
        Stream<CalEvent> fromFeatures = providers.stream().flatMap(p -> {
            try {
                return p.events(from, to).stream();
            } catch (RuntimeException e) {   // 한 기능이 실패해도 캘린더는 보여준다
                return Stream.empty();
            }
        });
        return Stream.concat(mine(from, to).stream(), fromFeatures)
                .filter(e -> e.overlaps(from, to, z))
                .sorted(Comparator.comparing((CalEvent e) -> e.firstDay(z)).thenComparing(ORDER))
                .toList();
    }

    public List<CalEvent> day(LocalDate d) {
        return range(d, d.plusDays(1));
    }

    public CalEvent create(Input in) {
        UUID id = UUID.randomUUID();
        Row r = check(in);
        jdbc.sql("""
                insert into calendar_events(id, area, title, memo, all_day, start_date, end_date, start_at, end_at)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(id, r.area.name(), r.title, r.memo, r.allDay, r.startDate, r.endDate, r.startAt, r.endAt).update();
        return get(id);
    }

    public CalEvent update(String id, Input in) {
        UUID u = uuid(id);
        get(u);
        Row r = check(in);
        jdbc.sql("""
                update calendar_events set area = ?, title = ?, memo = ?, all_day = ?, start_date = ?, end_date = ?,
                    start_at = ?, end_at = ?, updated_at = now() where id = ?""")
                .params(r.area.name(), r.title, r.memo, r.allDay, r.startDate, r.endDate, r.startAt, r.endAt, u).update();
        return get(u);
    }

    /** 지운 표시만 남긴다 (나중에 구글 캘린더에서도 지우려고) */
    public void delete(String id) {
        UUID u = uuid(id);
        get(u);
        jdbc.sql("update calendar_events set deleted_at = now(), updated_at = now() where id = ?").param(u).update();
    }

    // ------------------------------------------------------------ 내부
    private record Row(Area area, String title, String memo, boolean allDay, LocalDate startDate, LocalDate endDate,
                       OffsetDateTime startAt, OffsetDateTime endAt) {}

    private Row check(Input in) {
        if (in == null) throw new BusinessException("일정 내용이 없어요");
        String title = in.title() == null ? "" : in.title().strip();
        if (title.isEmpty()) throw new BusinessException("일정 제목을 적어주세요");
        if (title.length() > 100) throw new BusinessException("제목은 100자까지예요");
        if (in.date() == null) throw new BusinessException("날짜를 골라주세요");
        Area area = in.area() == null ? Area.PERSONAL : in.area();
        String memo = in.memo() == null ? "" : in.memo().strip();
        if (memo.length() > 2000) throw new BusinessException("메모는 2000자까지예요");
        if (in.allDay()) {
            LocalDate last = in.endDate() == null ? in.date() : in.endDate();
            if (last.isBefore(in.date())) throw new BusinessException("끝나는 날이 시작보다 빨라요");
            if (ChronoUnit.DAYS.between(in.date(), last) > 60) throw new BusinessException("종일 일정은 60일까지예요");
            return new Row(area, title, memo, true, in.date(), last.plusDays(1), null, null);
        }
        if (in.startTime() == null) throw new BusinessException("시작 시각을 골라주세요");
        ZoneId z = props.zoneId();
        OffsetDateTime s = in.date().atTime(in.startTime()).atZone(z).toOffsetDateTime();
        OffsetDateTime e = in.endTime() == null ? s.plusHours(1) : in.date().atTime(in.endTime()).atZone(z).toOffsetDateTime();
        if (e.isBefore(s)) throw new BusinessException("끝 시각이 시작보다 빨라요");
        return new Row(area, title, memo, false, null, null, s, e);
    }

    private List<CalEvent> mine(LocalDate from, LocalDate to) {
        ZoneId z = props.zoneId();
        OffsetDateTime f = from.atStartOfDay(z).toOffsetDateTime(), t = to.atStartOfDay(z).toOffsetDateTime();
        return jdbc.sql("""
                select * from calendar_events where deleted_at is null and (
                  (all_day and start_date < ? and end_date > ?) or (not all_day and start_at < ? and end_at >= ?))""")
                .params(to, from, t, f).query(this::map).list();
    }

    private CalEvent get(UUID id) {
        return jdbc.sql("select * from calendar_events where id = ? and deleted_at is null").param(id).query(this::map).optional()
                .orElseThrow(() -> new BusinessException("일정이 없어요 (이미 지웠을 수 있어요)"));
    }

    private CalEvent map(ResultSet rs, int n) throws SQLException {
        String id = rs.getObject("id", UUID.class).toString().replace("-", "");
        Area area = Area.valueOf(rs.getString("area"));
        String title = rs.getString("title"), memo = rs.getString("memo"), link = "calendar";
        if (rs.getBoolean("all_day")) {
            LocalDate s = rs.getObject("start_date", LocalDate.class), e = rs.getObject("end_date", LocalDate.class);
            return CalEvent.allDay(id, area, title, memo, s, e.minusDays(1), link + "/" + s, "mine", true);
        }
        ZoneId z = props.zoneId();
        OffsetDateTime s = rs.getObject("start_at", OffsetDateTime.class).atZoneSameInstant(z).toOffsetDateTime();
        OffsetDateTime e = rs.getObject("end_at", OffsetDateTime.class).atZoneSameInstant(z).toOffsetDateTime();
        return CalEvent.timed(id, area, title, memo, s, e, link + "/" + s.toLocalDate(), "mine", true);
    }

    /** 32자(하이픈 없음) 또는 36자 UUID */
    private static UUID uuid(String id) {
        try {
            String s = id == null ? "" : id.strip();
            if (s.length() == 32) s = s.replaceFirst("(\\w{8})(\\w{4})(\\w{4})(\\w{4})(\\w{12})", "$1-$2-$3-$4-$5");
            return UUID.fromString(s);
        } catch (IllegalArgumentException e) {
            throw new BusinessException("직접 넣은 일정만 여기서 고칠 수 있어요");
        }
    }
}
